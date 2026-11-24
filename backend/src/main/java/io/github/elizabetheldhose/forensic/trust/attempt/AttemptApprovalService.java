package io.github.elizabetheldhose.forensic.trust.attempt;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.attempt.AttemptRepository.AttemptRow;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AttemptResponse;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.PendingAttemptDto;
import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateRepository;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentOutbox;
import io.github.elizabetheldhose.forensic.trust.payment.UnresolvedPayments;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The signed-in user's decision on a NEEDS_USER attempt. Approval re-runs checks 4 to 9 under
 * the same locks as the gate (attempt → mandate → snapshot → period → ledger head) and reserves
 * only if they still pass; limits may have been used up while the attempt was waiting.
 */
@Service
public class AttemptApprovalService {
    private final AttemptRepository attempts;
    private final SnapshotRepository snapshots;
    private final MandateRepository mandates;
    private final LimitChecks limits;
    private final AuthorizationGate gate;
    private final LedgerService ledger;
    private final PaymentOutbox payments;
    private final UnresolvedPayments unresolved;
    private final Clock clock;

    public AttemptApprovalService(AttemptRepository attempts, SnapshotRepository snapshots, MandateRepository mandates,
                                  LimitChecks limits, AuthorizationGate gate, LedgerService ledger,
                                  PaymentOutbox payments, UnresolvedPayments unresolved, Clock clock) {
        this.attempts = attempts;
        this.snapshots = snapshots;
        this.mandates = mandates;
        this.limits = limits;
        this.gate = gate;
        this.ledger = ledger;
        this.payments = payments;
        this.unresolved = unresolved;
        this.clock = clock;
    }

    /** How long an attempt waits for the user before it expires. */
    public static final Duration PENDING_TTL = Duration.ofHours(24);
    /** Expired attempts stay listed (as expired) for this long after they expire. */
    static final Duration SHOW_EXPIRED_FOR = Duration.ofDays(7);
    static final String EXPIRED_REASON = "You didn’t answer within 24 hours, so this payment expired.";

    @Transactional(readOnly = true)
    public List<PendingAttemptDto> pending(long userId) {
        Instant now = clock.instant();
        return attempts.pendingForUser(userId, now.minus(SHOW_EXPIRED_FOR)).stream().map(row -> {
            Instant expiresAt = row.createdAt().plus(PENDING_TTL);
            boolean expired = "EXPIRED".equals(row.state()) || !now.isBefore(expiresAt);
            return new PendingAttemptDto(row.id(), row.mandateId(), row.agentName(), row.amountPaise(),
                    expired ? "EXPIRED" : row.state(), expired, row.failedCheck(),
                    expired ? EXPIRED_REASON : row.reason(),
                    row.snapshotId() == null ? List.of()
                            : snapshots.lines(row.snapshotId()).stream().map(SnapshotService::toDto).toList(),
                    row.createdAt(), expiresAt);
        }).toList();
    }

    /**
     * Expires one NEEDS_USER attempt that has waited {@link #PENDING_TTL}; called by the
     * housekeeping job, one attempt per transaction. Lock order: payment_attempt → ledger_head.
     *
     * @return true if this call expired it
     */
    @Transactional
    public boolean expireIfDue(UUID attemptId) {
        Instant now = UtcMicros.truncate(clock.instant());
        return attempts.expire(attemptId, now.minus(PENDING_TTL), now, EXPIRED_REASON).map(row -> {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("attemptId", row.id().toString());
            payload.put("mandateId", row.mandateId().toString());
            payload.put("snapshotId", row.snapshotId() == null ? null : row.snapshotId().toString());
            payload.put("amountPaise", row.amountPaise());
            payload.put("payloadHash", Hashing.hex(row.payloadHash()));
            payload.put("state", "EXPIRED");
            payload.put("failedCheck", "EXPIRED");
            ledger.append(row.userId(), "ATTEMPT_EXPIRED", payload);
            return true;
        }).orElse(false);
    }

    @Transactional
    public AttemptResponse approve(long userId, UUID attemptId) {
        Instant now = UtcMicros.truncate(clock.instant());
        AttemptRow attempt = lockPending(userId, attemptId);
        // Approving starts a payment, so the one-unresolved-payment rule applies. The attempt stays NEEDS_USER (and
        // can still be approved after the other payment settles, or expire). The partial unique index backs this
        // up if two approvals race; TrustExceptionHandler turns that into the same 409.
        if (unresolved.exists(userId)) {
            throw TrustProblem.conflict(UnresolvedPayments.CODE, UnresolvedPayments.MESSAGE);
        }
        CheckLog log = new CheckLog();
        // Re-checks 4 to 9 against CURRENT state: the mandate is still ACTIVE and unexpired, the agent key
        // is still ACTIVE, and price, availability and limits still hold (the weekly limit is judged
        // against the IST week of this approval, and that is the week that gets reserved).
        // Deliberately NOT re-checked: signature, timestamp freshness and nonce (checks 1-3). They
        // authenticate the agent's request, which was verified once when the attempt was stored; replaying
        // them now would fail every attempt that waited more than 2 minutes. This request is authenticated
        // by the user's own session instead, and the attempt's lifetime is bounded by PENDING_TTL.
        // The seller checks (SELLER_UNVERIFIED, NEW_SELLER) are also not re-run: the user's approval of THIS
        // attempt is the answer to them. It is never stored as trust in the seller.
        LimitChecks.Outcome outcome = attempt.snapshotId() == null ? null
                : limits.evaluate(new LimitChecks.Input(userId, attempt.mandateId(), attempt.snapshotId(), null,
                attempt.amountPaise(), "INR", attempt.id(), now), log);
        if (outcome == null) {
            throw new IllegalStateException("A NEEDS_USER attempt always has a snapshot.");
        }
        String state;
        String failed = null;
        String reason;
        if (outcome.ok()) {
            mandates.reserve(attempt.mandateId(), outcome.passed().week(), attempt.amountPaise());
            payments.enqueue(attempt.id(), outcome.passed().week(), now);
            state = "APPROVED";
            reason = "Approved by you.";
        } else {
            state = "REJECTED";
            failed = outcome.failed().failureCode();
            reason = outcome.reason();
        }
        attempts.decide(attempt.id(), state, failed, reason, outcome.snapshotId(), now);
        Map<String, Object> payload = payload(attempt, state, failed);
        payload.put("checks", log.toPayload());
        // A refused approval (mandate or agent no longer active, price or stock changed, limit used up) is
        // its own ledger type so the history never says "you approved" for a payment that did not happen.
        ledger.append(userId, outcome.ok() ? "ATTEMPT_USER_APPROVED" : "ATTEMPT_APPROVAL_REFUSED", payload);
        return new AttemptResponse(attempt.id(), state, failed, reason, gate.remaining(attempt.mandateId(), now));
    }

    @Transactional
    public AttemptResponse decline(long userId, UUID attemptId) {
        Instant now = UtcMicros.truncate(clock.instant());
        AttemptRow attempt = lockPending(userId, attemptId);
        String reason = "Declined by you.";
        attempts.decide(attempt.id(), "REJECTED", "USER_DECLINED", reason, attempt.snapshotId(), now);
        ledger.append(userId, "ATTEMPT_USER_DECLINED", payload(attempt, "REJECTED", "USER_DECLINED"));
        return new AttemptResponse(attempt.id(), "REJECTED", "USER_DECLINED", reason,
                gate.remaining(attempt.mandateId(), now));
    }

    private AttemptRow lockPending(long userId, UUID attemptId) {
        AttemptRow attempt = attempts.lockForUser(attemptId, userId)
                .orElseThrow(() -> TrustProblem.notFound("Payment attempt"));
        if ("EXPIRED".equals(attempt.state()) || ("NEEDS_USER".equals(attempt.state())
                && !clock.instant().isBefore(attempt.createdAt().plus(PENDING_TTL)))) {
            // Decided by the clock, not by the job: an overdue attempt is refused even before the
            // housekeeping job has marked it EXPIRED.
            throw TrustProblem.conflict("attempt_expired", EXPIRED_REASON);
        }
        if (!"NEEDS_USER".equals(attempt.state())) {
            throw TrustProblem.conflict("attempt_not_pending",
                    "This payment is no longer waiting for you (it is " + attempt.state().toLowerCase() + ").");
        }
        return attempt;
    }

    private static Map<String, Object> payload(AttemptRow attempt, String state, String failed) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("attemptId", attempt.id().toString());
        payload.put("mandateId", attempt.mandateId().toString());
        payload.put("snapshotId", attempt.snapshotId() == null ? null : attempt.snapshotId().toString());
        payload.put("amountPaise", attempt.amountPaise());
        payload.put("payloadHash", Hashing.hex(attempt.payloadHash()));
        payload.put("state", state);
        payload.put("failedCheck", failed);
        return payload;
    }
}
