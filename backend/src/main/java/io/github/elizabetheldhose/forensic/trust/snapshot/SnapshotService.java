package io.github.elizabetheldhose.forensic.trust.snapshot;

import io.github.elizabetheldhose.forensic.cart.dto.BillDto;
import io.github.elizabetheldhose.forensic.cart.service.BillCalculator;
import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.agent.AgentRequestAuth;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotLineDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotRequest;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.CartLine;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.LineRow;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.SnapshotRow;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Freezes the agent owner's current cart at CURRENT catalog prices. The request is signed by the
 * agent over:
 *
 * <pre>
 * limely-snapshot-request-v1
 * nonce=&lt;nonce&gt;
 * timestamp=&lt;unix seconds&gt;
 * </pre>
 */
@Service
public class SnapshotService {
    private final SnapshotRepository snapshots;
    private final AgentRequestAuth auth;
    private final BillCalculator bill;
    private final Clock clock;

    public SnapshotService(SnapshotRepository snapshots, AgentRequestAuth auth, BillCalculator bill, Clock clock) {
        this.snapshots = snapshots;
        this.auth = auth;
        this.bill = bill;
        this.clock = clock;
    }

    public static String canonicalRequest(String nonce, long timestamp) {
        return "limely-snapshot-request-v1\nnonce=" + nonce + "\ntimestamp=" + timestamp;
    }

    @Transactional
    public SnapshotDto create(String agentIdHeader, String signature, SnapshotRequest request) {
        if (request == null || request.nonce() == null || !AgentRequestAuth.NONCE.matcher(request.nonce()).matches()) {
            throw TrustProblem.badRequest("nonce must be 16 to 64 characters of A-Z, a-z, 0-9, '_' or '-'.");
        }
        if (request.timestamp() == null || request.timestamp() < 0 || request.timestamp() > 99_999_999_999L) {
            throw TrustProblem.badRequest("timestamp must be Unix time in seconds.");
        }
        Agent agent = auth.verify(agentIdHeader, canonicalRequest(request.nonce(), request.timestamp()), signature)
                .orElseThrow(() -> TrustProblem.unauthorizedAgent("SIGNATURE",
                        "The agent signature is not valid."));
        Instant now = UtcMicros.truncate(clock.instant());
        if (!AgentRequestAuth.fresh(request.timestamp(), now)) {
            throw TrustProblem.unauthorizedAgent("STALE_TIMESTAMP",
                    "The request timestamp is more than 2 minutes from server time.");
        }
        if (!auth.consumeNonce(agent.agentId(), request.nonce(), now)) {
            throw TrustProblem.unauthorizedAgent("NONCE_REUSED", "This nonce was already used.");
        }

        List<CartLine> cart = snapshots.userCartLines(agent.userId());
        if (cart.isEmpty()) {
            throw new TrustProblem(HttpStatus.UNPROCESSABLE_ENTITY, "Cart is empty", "cart_empty",
                    "The cart is empty, so there is nothing to snapshot.");
        }
        for (CartLine line : cart) {
            if (!line.active() || line.stockQty() < line.quantity()) {
                throw new TrustProblem(HttpStatus.UNPROCESSABLE_ENTITY, "Product unavailable", "product_unavailable",
                        "'" + line.slug() + "' is unavailable in the requested quantity. Update the cart first.");
            }
            if (line.slug().contains("|") || line.categorySlug().contains("|")) {
                throw new IllegalStateException("Catalog slug contains the canonical separator");
            }
        }
        BillDto priced = bill.calculate(cart.stream()
                .map(line -> new BillCalculator.PricedQuantity(line.pricePaise(), line.mrpPaise(), line.quantity()))
                .toList());
        List<LineRow> lines = cart.stream().map(line -> new LineRow(line.productId(), line.slug(), line.name(),
                line.sellerId(), line.categorySlug(), line.quantity(), line.pricePaise())).toList();

        SnapshotRow unhashed = new SnapshotRow(UUID.randomUUID(), agent.userId(), agent.agentId(), "INR",
                priced.itemTotalPaise(), priced.deliveryFeePaise(), priced.handlingFeePaise(), priced.toPayPaise(),
                null, now);
        SnapshotRow row = new SnapshotRow(unhashed.id(), unhashed.userId(), unhashed.agentId(), unhashed.currency(),
                unhashed.itemTotalPaise(), unhashed.deliveryFeePaise(), unhashed.handlingFeePaise(),
                unhashed.totalPaise(), SnapshotCanonical.hash(unhashed, lines), now);
        snapshots.insert(row, lines);
        return toDto(row, lines);
    }

    public static SnapshotDto toDto(SnapshotRow row, List<LineRow> lines) {
        return new SnapshotDto(row.id(), Hashing.hex(row.snapshotHash()), row.currency(),
                lines.stream().map(SnapshotService::toDto).toList(), row.itemTotalPaise(), row.deliveryFeePaise(),
                row.handlingFeePaise(), row.totalPaise(), row.createdAt());
    }

    public static SnapshotLineDto toDto(LineRow line) {
        return new SnapshotLineDto(line.productId(), line.productSlug(), line.productName(), line.sellerId(),
                line.categorySlug(), line.quantity(), line.unitPricePaise(),
                (long) line.unitPricePaise() * line.quantity());
    }
}
