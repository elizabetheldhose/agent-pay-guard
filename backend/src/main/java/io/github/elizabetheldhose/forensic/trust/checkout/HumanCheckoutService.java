package io.github.elizabetheldhose.forensic.trust.checkout;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.attempt.AttemptRepository;
import io.github.elizabetheldhose.forensic.trust.attempt.AttemptRepository.AttemptRow;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.Blocker;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.CheckoutPayment;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotDto;
import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentOutbox;
import io.github.elizabetheldhose.forensic.trust.payment.UnresolvedPayments;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A signed-in user pays for their WHOLE cart. The session identifies the person and paying is their own consent, so
 * there is no mandate, no weekly budget and no agent signature. Everything after that is the agent pipeline: a frozen
 * cart snapshot, a stored attempt (payer USER), the outbox, the exactly-once executor, the mocked processor, the
 * ledger, and the cart being cleared when the payment SUCCEEDS.
 *
 * <p>What can stop it: an unresolved payment of either payer (the V12 rule), a Limely Assistant task that is working
 * on the same cart, an empty cart, or a cart that is no longer the one the user saw. All of these refuse the request
 * and store nothing, so the same checkout can be sent again.</p>
 *
 * <p>Idempotency: one key per checkout attempt. The key is stored hashed with the user id, so it cannot collide with
 * another user's key or with an agent's key (the stored form starts with {@code u:}, which agent keys cannot
 * contain). The same key again returns the payment it created; it never creates a second one.</p>
 *
 * <p>Lock order is the gate's: attempt, then the ledger head last.</p>
 */
@Service
public class HumanCheckoutService {
    private static final Pattern KEY = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    private static final int RACE_RETRIES = 3;
    public static final String ASSISTANT_ACTIVE_CODE = "assistant_task_active";
    public static final String ASSISTANT_ACTIVE_MESSAGE = "Limely Assistant is working on your cart.";
    public static final String CART_CHANGED_CODE = "cart_changed";

    private final AttemptRepository attempts;
    private final SnapshotService snapshots;
    private final PaymentOutbox outbox;
    private final LedgerService ledger;
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    public HumanCheckoutService(AttemptRepository attempts, SnapshotService snapshots,
                                PaymentOutbox outbox, LedgerService ledger, NamedParameterJdbcTemplate jdbc,
                                PlatformTransactionManager transactions, Clock clock) {
        this.attempts = attempts;
        this.snapshots = snapshots;
        this.outbox = outbox;
        this.ledger = ledger;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /** The stored idempotency key of a person's checkout. {@code u:} is outside the agent key alphabet. */
    static String storedKey(long userId, String clientKey) {
        return "u:" + Hashing.hex(Hashing.sha256(userId + ":" + clientKey)).substring(0, 62);
    }

    private static byte[] payloadHash(long userId, String clientKey) {
        return Hashing.sha256("payer=USER\nuserId=" + userId + "\nkey=" + clientKey);
    }

    /**
     * Pays for the whole cart. Must not be called inside another transaction (see the retry below).
     *
     * @return the payment (PENDING for a new checkout; whatever it is now for a repeated key)
     */
    public CheckoutPayment checkout(long userId, String clientKey, Long expectedTotalPaise) {
        if (clientKey == null || !KEY.matcher(clientKey).matches()) {
            throw TrustProblem.badRequest("Idempotency-Key must be 8 to 64 characters of A-Z, a-z, 0-9, '_' or '-'.");
        }
        if (expectedTotalPaise == null || expectedTotalPaise < 1) {
            throw TrustProblem.badRequest("expectedTotalPaise is required: the total the user was shown.");
        }
        DataIntegrityViolationException race = null;
        for (int run = 1; run <= RACE_RETRIES; run++) {
            try {
                return tx.execute(status -> checkoutOnce(userId, clientKey, expectedTotalPaise));
            } catch (DataIntegrityViolationException failure) {
                if (!UnresolvedPayments.isViolation(failure)) {
                    throw failure;
                }
                // Another payment of this user was approved first and is still unresolved. Everything this run
                // wrote rolled back; run again so the pre-check answers with the clear 409.
                race = failure;
            }
        }
        throw race;
    }

    private CheckoutPayment checkoutOnce(long userId, String clientKey, long expectedTotalPaise) {
        String key = storedKey(userId, clientKey);
        Optional<AttemptRow> existing = attempts.findByKey(key);
        if (existing.isPresent()) {
            return replay(existing.get(), userId);
        }
        Blocker blocker = blocker(userId);
        if (blocker != null) {
            // The "unresolved payment" may be THIS checkout, committed by a double click that ran a moment ahead of
            // us (the lookup above ran before it committed). Look again before refusing: it is a replay, not a refusal.
            Optional<AttemptRow> justStored = attempts.findByKey(key);
            if (justStored.isPresent()) {
                return replay(justStored.get(), userId);
            }
            throw TrustProblem.conflict(blocker.code(), blocker.message());
        }
        SnapshotDto snapshot = snapshots.freezeWholeCart(userId);
        if (snapshot.totalPaise() != expectedTotalPaise) {
            throw TrustProblem.conflict(CART_CHANGED_CODE,
                    "Your cart changed. Check the new total before paying.");
        }
        Instant now = UtcMicros.truncate(clock.instant());
        Optional<UUID> inserted = attempts.insertUserApproved(key, userId, snapshot.snapshotId(),
                snapshot.totalPaise(), payloadHash(userId, clientKey), now);
        if (inserted.isEmpty()) {
            // The same key was being stored by another request that has now committed.
            return replay(attempts.findByKey(key).orElseThrow(), userId);
        }
        UUID attemptId = inserted.get();
        // Queue the payment in the SAME transaction that stores it: nothing is reserved, so no week.
        outbox.enqueue(attemptId, null, now);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("attemptId", attemptId.toString());
        payload.put("payer", "USER");
        payload.put("snapshotId", snapshot.snapshotId().toString());
        payload.put("snapshotHash", snapshot.snapshotHash());
        payload.put("currency", snapshot.currency());
        payload.put("itemTotalPaise", snapshot.itemTotalPaise());
        payload.put("deliveryFeePaise", snapshot.deliveryFeePaise());
        payload.put("handlingFeePaise", snapshot.handlingFeePaise());
        payload.put("amountPaise", snapshot.totalPaise());
        ledger.append(userId, "CHECKOUT_STARTED", payload);
        return new CheckoutPayment(attemptId, "USER", snapshot.totalPaise(), "PENDING", now);
    }

    private CheckoutPayment replay(AttemptRow stored, long userId) {
        if (stored.userId() != userId || !"USER".equals(payerOf(stored.id()))) {
            // Cannot happen with the hashed key; never answer with someone else's payment.
            throw TrustProblem.conflict("idempotency_conflict",
                    "This Idempotency-Key was already used for a different request.");
        }
        String executionState = jdbc.queryForObject("SELECT execution_state FROM payment_attempt WHERE id = :id",
                new MapSqlParameterSource("id", stored.id()), String.class);
        return new CheckoutPayment(stored.id(), "USER", stored.amountPaise(), executionState, stored.createdAt());
    }

    private String payerOf(UUID attemptId) {
        return jdbc.queryForObject("SELECT payer FROM payment_attempt WHERE id = :id",
                new MapSqlParameterSource("id", attemptId), String.class);
    }

    /** What stops this user paying right now, or null. An unresolved payment is reported before an active task. */
    @Transactional(readOnly = true)
    public Blocker blocker(long userId) {
        Optional<Blocker> payment = jdbc.query("""
                        SELECT id, payer, execution_state FROM payment_attempt
                        WHERE user_id = :userId AND state = 'APPROVED'
                          AND execution_state IN ('PENDING', 'EXECUTING', 'UNKNOWN', 'MANUAL_REVIEW')
                        ORDER BY created_at DESC LIMIT 1
                        """, new MapSqlParameterSource("userId", userId),
                (rs, n) -> new Blocker(UnresolvedPayments.CODE, UnresolvedPayments.MESSAGE, rs.getString("payer"),
                        rs.getObject("id", UUID.class), rs.getString("execution_state"))).stream().findFirst();
        if (payment.isPresent()) {
            return payment.get();
        }
        Boolean taskActive = jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM assistant_task
                                       WHERE user_id = :userId AND state IN ('RUNNING', 'AWAITING_USER', 'PAYING'))
                        """, new MapSqlParameterSource("userId", userId), Boolean.class);
        if (Boolean.TRUE.equals(taskActive)) {
            return new Blocker(ASSISTANT_ACTIVE_CODE, ASSISTANT_ACTIVE_MESSAGE, null, null, null);
        }
        return null;
    }

    /** One of the user's own payments (either payer), for the checkout page to poll. */
    @Transactional(readOnly = true)
    public Optional<CheckoutPayment> payment(long userId, UUID paymentId) {
        return jdbc.query("""
                        SELECT id, payer, amount_paise, execution_state, created_at FROM payment_attempt
                        WHERE id = :id AND user_id = :userId AND state = 'APPROVED'
                        """, new MapSqlParameterSource("id", paymentId).addValue("userId", userId),
                (rs, n) -> new CheckoutPayment(rs.getObject("id", UUID.class), rs.getString("payer"),
                        rs.getLong("amount_paise"), rs.getString("execution_state"),
                        rs.getObject("created_at", java.time.OffsetDateTime.class).toInstant())).stream().findFirst();
    }
}
