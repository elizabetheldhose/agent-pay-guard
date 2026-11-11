package io.github.elizabetheldhose.forensic.trust.attempt;

import io.github.elizabetheldhose.forensic.cart.dto.BillDto;
import io.github.elizabetheldhose.forensic.cart.service.BillCalculator;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.IstWeek;
import io.github.elizabetheldhose.forensic.trust.crypto.Rupees;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateRepository;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateRepository.MandateRow;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotCanonical;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.LineRow;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.ProductState;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.SnapshotRow;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Gate checks 4 to 9 (mandate, snapshot, category, price, availability, per-order and weekly
 * limit). Shared by the gate and by the user's approval of a NEEDS_USER attempt, which re-runs
 * them under the same locks before reserving.
 *
 * <p>Locks taken, in trust lock order: mandate FOR SHARE (check 4) → snapshot FOR UPDATE
 * (check 5) → this week's mandate_period FOR UPDATE (check 9). Spending is read only in check 9,
 * under the period lock.</p>
 */
@Component
class LimitChecks {
    private final MandateRepository mandates;
    private final SnapshotRepository snapshots;
    private final BillCalculator bill;

    LimitChecks(MandateRepository mandates, SnapshotRepository snapshots, BillCalculator bill) {
        this.mandates = mandates;
        this.snapshots = snapshots;
        this.bill = bill;
    }

    /**
     * @param expectedSnapshotHash the hash the agent signed, or null when re-checking an attempt
     *                             whose signed hash was already matched
     * @param attemptId            the attempt being decided (excluded from the "snapshot used" check)
     */
    record Input(long userId, UUID mandateId, UUID snapshotId, String expectedSnapshotHash, long amountPaise,
                 String currency, UUID attemptId, Instant now) {}

    /** Everything a passing evaluation found; the period row is locked when this is returned. */
    record Passed(MandateRow mandate, SnapshotRow snapshot, List<LineRow> lines, LocalDate week, long spentBefore) {}

    /** {@code failed} is null when every check passed. {@code snapshotId} is the id safe to link. */
    record Outcome(Check failed, String reason, UUID snapshotId, MandateRow mandate, Passed passed) {
        boolean ok() {
            return failed == null;
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    Outcome evaluate(Input in, CheckLog log) {
        // 4. Mandate: ACTIVE, owned by the same user, now within its validity window, same currency.
        Optional<MandateRow> found = mandates.findForShare(in.mandateId());
        if (found.isEmpty() || found.get().userId() != in.userId()) {
            return fail(log, Check.MANDATE, "These limits do not exist for this user.", null, null);
        }
        MandateRow mandate = found.get();
        String status = mandate.effectiveStatus(in.now());
        if (!"ACTIVE".equals(status)) {
            return fail(log, Check.MANDATE, "These limits are " + status.toLowerCase() + ".", null, mandate);
        }
        if (!"ACTIVE".equals(mandate.agentStatus())) {
            return fail(log, Check.MANDATE, "The agent for these limits was revoked.", null, mandate);
        }
        if (in.now().isBefore(mandate.validFrom()) || !in.now().isBefore(mandate.validUntil())) {
            return fail(log, Check.MANDATE, "These limits are not valid right now.", null, mandate);
        }
        if (!mandate.currency().equals(in.currency())) {
            return fail(log, Check.MANDATE, "Currency must be " + mandate.currency() + ".", null, mandate);
        }
        log.pass(Check.MANDATE);

        // 5. Snapshot: the same user's, untampered, matching what was signed, not already paid for.
        Optional<SnapshotRow> locked = snapshots.lock(in.snapshotId());
        if (locked.isEmpty() || locked.get().userId() != in.userId()) {
            return fail(log, Check.SNAPSHOT, "The cart snapshot does not exist for this user.", null, mandate);
        }
        SnapshotRow snapshot = locked.get();
        List<LineRow> lines = snapshots.lines(snapshot.id());
        if (!Hashing.same(snapshot.snapshotHash(), SnapshotCanonical.hash(snapshot, lines))) {
            return fail(log, Check.SNAPSHOT, "The cart snapshot failed its integrity check.", snapshot.id(), mandate);
        }
        if (in.expectedSnapshotHash() != null
                && !Hashing.same(snapshot.snapshotHash(), HexFormat.of().parseHex(in.expectedSnapshotHash()))) {
            return fail(log, Check.SNAPSHOT, "snapshotHash does not match the cart snapshot.", snapshot.id(), mandate);
        }
        if (snapshots.usedByApprovedAttempt(snapshot.id(), in.attemptId())) {
            return fail(log, Check.SNAPSHOT, "This cart snapshot was already approved for payment.", snapshot.id(),
                    mandate);
        }
        log.pass(Check.SNAPSHOT);

        // 6. Every line's category is allowed.
        for (LineRow line : lines) {
            if (!mandate.allowedCategories().contains(line.categorySlug())) {
                return fail(log, Check.CATEGORY, "'" + line.productName() + "' is in category '"
                        + line.categorySlug() + "', which these limits do not allow.", snapshot.id(), mandate);
            }
        }
        log.pass(Check.CATEGORY);

        // 7. Amount is exactly the snapshot total, every price is still the catalog price, and the
        //    bill recomputed today (fees included) is still the same total: no hidden fees.
        Map<Long, ProductState> current = snapshots.productStates(lines.stream().map(LineRow::productId).toList());
        if (in.amountPaise() != snapshot.totalPaise()) {
            return fail(log, Check.PRICE, "The amount " + Rupees.format(in.amountPaise())
                    + " is not the cart total " + Rupees.format(snapshot.totalPaise()) + ".", snapshot.id(), mandate);
        }
        for (LineRow line : lines) {
            ProductState state = current.get(line.productId());
            if (state == null || state.pricePaise() != line.unitPricePaise()) {
                return fail(log, Check.PRICE, "The price of '" + line.productName() + "' changed since the snapshot.",
                        snapshot.id(), mandate);
            }
        }
        BillDto recomputed = bill.calculate(lines.stream().map(line -> new BillCalculator.PricedQuantity(
                line.unitPricePaise(), current.get(line.productId()).mrpPaise(), line.quantity())).toList());
        if (recomputed.toPayPaise() != snapshot.totalPaise()) {
            return fail(log, Check.PRICE, "Fees changed since the snapshot; the total would now be "
                    + Rupees.format(recomputed.toPayPaise()) + ".", snapshot.id(), mandate);
        }
        log.pass(Check.PRICE);

        // 7b. Every product is still sold, in the snapshot quantity.
        for (LineRow line : lines) {
            ProductState state = current.get(line.productId());
            if (!state.active() || state.stockQty() < line.quantity()) {
                return fail(log, Check.AVAILABILITY, "'" + line.productName()
                        + "' is no longer available in that quantity.", snapshot.id(), mandate);
            }
        }
        log.pass(Check.AVAILABILITY);

        // 8. Per-order limit.
        if (in.amountPaise() > mandate.perOrderLimitPaise()) {
            return fail(log, Check.PER_ORDER_LIMIT, Rupees.format(in.amountPaise()) + " is above the "
                    + Rupees.format(mandate.perOrderLimitPaise()) + " per-order limit.", snapshot.id(), mandate);
        }
        log.pass(Check.PER_ORDER_LIMIT);

        // 9. Weekly limit, under the lock on this IST week's period row.
        LocalDate week = IstWeek.periodStart(in.now());
        long spent = mandates.lockPeriod(mandate.id(), week);
        if (spent + in.amountPaise() > mandate.weeklyLimitPaise()) {
            return fail(log, Check.WEEKLY_LIMIT, Rupees.format(mandate.weeklyLimitPaise()) + " weekly limit: "
                    + Rupees.format(Math.max(0, mandate.weeklyLimitPaise() - spent)) + " left this week.",
                    snapshot.id(), mandate);
        }
        log.pass(Check.WEEKLY_LIMIT);
        return new Outcome(null, null, snapshot.id(), mandate, new Passed(mandate, snapshot, lines, week, spent));
    }

    /** Sellers among the snapshot's lines that are unverified in the seller table right now. */
    java.util.Set<Long> unverifiedSellers(List<LineRow> lines) {
        return snapshots.unverifiedSellerIds(lines.stream().map(LineRow::sellerId).distinct().toList());
    }

    List<String> sellerNames(java.util.Collection<Long> sellerIds) {
        return snapshots.sellerNames(sellerIds);
    }

    private static Outcome fail(CheckLog log, Check check, String reason, UUID snapshotId, MandateRow mandate) {
        log.fail(check);
        return new Outcome(check, reason, snapshotId, mandate, null);
    }
}
