package io.github.elizabetheldhose.forensic.trust.attempt;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.agent.AgentRequestAuth;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.attempt.AttemptRepository.AttemptRow;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.IstWeek;
import io.github.elizabetheldhose.forensic.trust.crypto.Rupees;
import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AttemptRequest;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AttemptResponse;
import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateRepository;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateRepository.MandateRow;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentOutbox;
import io.github.elizabetheldhose.forensic.trust.payment.UnresolvedPayments;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The authorization gate for agent payment attempts. One transaction per attempt.
 *
 * <p>Order (the first failure decides):</p>
 * <ol>
 *   <li>SIGNATURE: valid Ed25519 signature by an ACTIVE key whose agent is the mandate's agent.
 *       Failures answer 401 and store nothing, so no stored decision is ever served to a caller
 *       that cannot sign.</li>
 *   <li>IDEMPOTENCY: same key + same payload hash returns the stored decision; same key with a
 *       different payload (or another agent) answers 409.</li>
 *   <li>TIMESTAMP within 2 minutes, then NONCE never used by this agent.</li>
 *   <li>PAYMENT_IN_PROGRESS: the user already has a payment whose money is not settled (PENDING, EXECUTING, UNKNOWN
 *       or MANUAL_REVIEW), through any mandate or agent. Stored as a REJECTED decision. When two requests race past
 *       this check, the partial unique index {@code uq_payment_attempt_user_unresolved} refuses the second approval;
 *       {@link #submit} then runs that request again in a new transaction, where this check now rejects it.</li>
 *   <li>Checks 4 to 9 in {@link LimitChecks}.</li>
 *   <li>SELLER_UNVERIFIED (a seller in the cart is not verified on the platform, read from the DB at
 *       decision time), SELLER = NEW_SELLER (a seller not in this mandate's allowlist) and ASK_ABOVE send
 *       the attempt to the user (NEEDS_USER, nothing reserved). SELLER_UNVERIFIED applies even to an
 *       allowlisted seller and even when newSellerRequiresApproval is false. When both seller reasons
 *       apply, the ledger records both and {@code failed_check} is SELLER_UNVERIFIED.</li>
 * </ol>
 * Otherwise the attempt is APPROVED and the amount is added to this week's spend in the same
 * transaction. Every stored decision is appended to the user's ledger with all check results.
 *
 * <p>The signed canonical string is {@link #canonical}.</p>
 */
@Service
public class AuthorizationGate {
    private static final Pattern UUID_TEXT = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern HASH_HEX = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    private static final int RACE_RETRIES = 3;
    private static final long MAX_AMOUNT = 1_000_000_000_000L;

    private final AgentRequestAuth auth;
    private final AttemptRepository attempts;
    private final MandateRepository mandates;
    private final LimitChecks limits;
    private final LedgerService ledger;
    private final PaymentOutbox payments;
    private final UnresolvedPayments unresolved;
    private final TransactionTemplate tx;
    private final Clock clock;

    public AuthorizationGate(AgentRequestAuth auth, AttemptRepository attempts, MandateRepository mandates,
                             LimitChecks limits, LedgerService ledger, PaymentOutbox payments,
                             UnresolvedPayments unresolved, PlatformTransactionManager transactions, Clock clock) {
        this.auth = auth;
        this.attempts = attempts;
        this.mandates = mandates;
        this.limits = limits;
        this.ledger = ledger;
        this.payments = payments;
        this.unresolved = unresolved;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /** HTTP status plus body; 200 for every stored decision, 401 for a failed signature. */
    public record GateResult(HttpStatus status, AttemptResponse body) {}

    /**
     * The exact string an agent signs (UTF-8, {@code \n}-joined, no trailing newline):
     * <pre>
     * limely-attempt-v1
     * mandateId=&lt;uuid&gt;
     * snapshotId=&lt;uuid&gt;
     * snapshotHash=&lt;64 hex&gt;
     * amountPaise=&lt;integer&gt;
     * currency=&lt;ISO 4217&gt;
     * nonce=&lt;nonce&gt;
     * timestamp=&lt;unix seconds&gt;
     * </pre>
     */
    public static String canonical(AttemptRequest r) {
        return "limely-attempt-v1\n"
                + "mandateId=" + r.mandateId() + "\n"
                + "snapshotId=" + r.snapshotId() + "\n"
                + "snapshotHash=" + r.snapshotHash() + "\n"
                + "amountPaise=" + r.amountPaise() + "\n"
                + "currency=" + r.currency() + "\n"
                + "nonce=" + r.nonce() + "\n"
                + "timestamp=" + r.timestamp();
    }

    /** Runs the whole decision in one transaction; must not be called inside another one (see the retry below). */
    public GateResult submit(String idempotencyKey, String agentIdHeader, String signature, AttemptRequest r) {
        DataIntegrityViolationException race = null;
        for (int run = 1; run <= RACE_RETRIES; run++) {
            try {
                return tx.execute(status -> submitOnce(idempotencyKey, agentIdHeader, signature, r));
            } catch (DataIntegrityViolationException failure) {
                if (!UnresolvedPayments.isViolation(failure)) {
                    throw failure;
                }
                // Another request for this user was approved first and is still unresolved. Everything this run
                // wrote (the attempt, the reservation) rolled back; run it again so the pre-check stores the
                // REJECTED decision with the clear reason.
                race = failure;
            }
        }
        throw race;
    }

    private GateResult submitOnce(String idempotencyKey, String agentIdHeader, String signature, AttemptRequest r) {
        validateShape(idempotencyKey, r);
        Instant now = UtcMicros.truncate(clock.instant());
        UUID mandateId = UUID.fromString(r.mandateId());
        UUID snapshotId = UUID.fromString(r.snapshotId());
        String canonical = canonical(r);
        CheckLog log = new CheckLog();

        // 1. SIGNATURE (and agent key, and the mandate's agent). Nothing is stored on failure.
        Optional<Agent> signer = auth.verify(agentIdHeader, canonical, signature);
        Optional<MandateRow> bound = signer.flatMap(agent -> mandates.find(mandateId)
                .filter(m -> m.agentId().equals(agent.agentId())));
        if (signer.isEmpty() || bound.isEmpty()) {
            return new GateResult(HttpStatus.UNAUTHORIZED, new AttemptResponse(null, "REJECTED",
                    Check.SIGNATURE.failureCode(), "The signature or agent is not valid for these limits.", null));
        }
        Agent agent = signer.get();
        log.pass(Check.SIGNATURE);
        byte[] payloadHash = Hashing.sha256("agentId=" + agent.agentId() + "\n" + canonical);

        // 2. IDEMPOTENCY. A concurrent request with the same key makes the insert wait for it.
        Optional<AttemptRow> existing = attempts.findByKey(idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), agent, payloadHash, now);
        }
        Optional<UUID> inserted = attempts.insertReceived(idempotencyKey, agent.userId(), agent.agentId(), mandateId,
                r.amountPaise(), payloadHash, now);
        if (inserted.isEmpty()) {
            return replay(attempts.findByKey(idempotencyKey).orElseThrow(), agent, payloadHash, now);
        }
        UUID attemptId = inserted.get();
        log.pass(Check.IDEMPOTENCY);

        // 3. TIMESTAMP, then NONCE.
        if (!AgentRequestAuth.fresh(r.timestamp(), now)) {
            log.fail(Check.TIMESTAMP);
            return decide(attemptId, agent, mandateId, null, r.amountPaise(), payloadHash, "REJECTED",
                    Check.TIMESTAMP, "The request timestamp is more than 2 minutes from server time.", log, now);
        }
        log.pass(Check.TIMESTAMP);
        if (!auth.consumeNonce(agent.agentId(), r.nonce(), now)) {
            log.fail(Check.NONCE);
            return decide(attemptId, agent, mandateId, null, r.amountPaise(), payloadHash, "REJECTED",
                    Check.NONCE, "This nonce was already used; the request is a replay.", log, now);
        }
        log.pass(Check.NONCE);

        // 3b. One unresolved payment per user.
        if (unresolved.exists(agent.userId())) {
            log.fail(Check.PAYMENT_IN_PROGRESS);
            return decide(attemptId, agent, mandateId, null, r.amountPaise(), payloadHash, "REJECTED",
                    Check.PAYMENT_IN_PROGRESS, UnresolvedPayments.MESSAGE, log, now);
        }
        log.pass(Check.PAYMENT_IN_PROGRESS);

        // 4-9.
        LimitChecks.Outcome outcome = limits.evaluate(new LimitChecks.Input(agent.userId(), mandateId, snapshotId,
                r.snapshotHash(), r.amountPaise(), r.currency(), attemptId, now), log);
        if (!outcome.ok()) {
            return decide(attemptId, agent, mandateId, outcome.snapshotId(), r.amountPaise(), payloadHash,
                    "REJECTED", outcome.failed(), outcome.reason(), log, now);
        }
        LimitChecks.Passed passed = outcome.passed();
        MandateRow mandate = passed.mandate();

        // 10. Unverified seller, seller outside the allowlist, or above the ask-above amount: the user
        //     decides; nothing is reserved.
        Check needsUser = null;
        String reason = null;

        // 10a. SELLER_UNVERIFIED: any seller in the snapshot that is not verified on the platform. Read
        //      from the seller table NOW, through the snapshot's seller ids. It is never taken from the
        //      caller and never stored in the snapshot, so it cannot be stale. It applies even to an
        //      allowlisted seller and even when newSellerRequiresApproval is false.
        Set<Long> unverified = limits.unverifiedSellers(passed.lines());
        boolean sellerUnverified = !unverified.isEmpty();
        if (sellerUnverified) {
            log.needsUser(Check.SELLER_UNVERIFIED, limits.sellerNames(unverified));
            needsUser = Check.SELLER_UNVERIFIED;
            reason = "The cart has items from a seller that is not verified on Limely.";
        } else {
            log.pass(Check.SELLER_UNVERIFIED);
        }

        // 10b. NEW_SELLER (Check.SELLER): a seller that is not in THIS mandate's allowlist.
        if (mandate.newSellerRequiresApproval()) {
            Set<Long> allowed = new HashSet<>(mandate.allowedSellerIds());
            Set<Long> notAllowed = new HashSet<>();
            passed.lines().forEach(line -> {
                if (!allowed.contains(line.sellerId())) {
                    notAllowed.add(line.sellerId());
                }
            });
            if (!notAllowed.isEmpty()) {
                log.needsUser(Check.SELLER, limits.sellerNames(notAllowed));
                if (needsUser == null) {
                    needsUser = Check.SELLER;
                    reason = "The cart has items from a seller you have not approved.";
                } else {
                    // Both apply. failed_check holds one code, so SELLER_UNVERIFIED wins there; the ledger's
                    // checks array records both as NEEDS_USER, and the reason names both.
                    reason = reason + " It also has items from a seller you have not approved.";
                }
            } else {
                log.pass(Check.SELLER);
            }
        } else {
            log.skip(Check.SELLER);
        }
        if (r.amountPaise() > mandate.askAbovePaise()) {
            log.needsUser(Check.ASK_ABOVE);
            if (needsUser == null) {
                needsUser = Check.ASK_ABOVE;
                reason = Rupees.format(r.amountPaise()) + " is above the " + Rupees.format(mandate.askAbovePaise())
                        + " you asked to approve yourself.";
            }
        } else {
            log.pass(Check.ASK_ABOVE);
        }
        if (needsUser != null) {
            return decide(attemptId, agent, mandateId, passed.snapshot().id(), r.amountPaise(), payloadHash,
                    "NEEDS_USER", needsUser, reason, log, now);
        }

        mandates.reserve(mandate.id(), passed.week(), r.amountPaise());
        // Queue the payment in the SAME transaction as the reservation, remembering which week it was
        // reserved in so a release always returns the budget there.
        payments.enqueue(attemptId, passed.week(), now);
        return decide(attemptId, agent, mandateId, passed.snapshot().id(), r.amountPaise(), payloadHash,
                "APPROVED", null, null, log, now);
    }

    private GateResult replay(AttemptRow stored, Agent agent, byte[] payloadHash, Instant now) {
        if (!stored.agentId().equals(agent.agentId()) || !Hashing.same(stored.payloadHash(), payloadHash)) {
            throw TrustProblem.conflict("idempotency_conflict",
                    "This Idempotency-Key was already used for a different request.");
        }
        return new GateResult(HttpStatus.OK, new AttemptResponse(stored.id(), stored.state(), stored.failedCheck(),
                stored.reason(), remaining(stored.mandateId(), now)));
    }

    private GateResult decide(UUID attemptId, Agent agent, UUID mandateId, UUID snapshotId, long amount,
                              byte[] payloadHash, String state, Check failed, String reason, CheckLog log,
                              Instant now) {
        String failedCode = failed == null ? null : failed.failureCode();
        attempts.decide(attemptId, state, failedCode, reason, snapshotId, now);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("attemptId", attemptId.toString());
        payload.put("agentId", agent.agentId().toString());
        payload.put("mandateId", mandateId.toString());
        payload.put("snapshotId", snapshotId == null ? null : snapshotId.toString());
        payload.put("amountPaise", amount);
        payload.put("payloadHash", Hashing.hex(payloadHash));
        payload.put("state", state);
        payload.put("failedCheck", failedCode);
        payload.put("checks", log.toPayload());
        if (!log.sellerReasons().isEmpty()) {
            payload.put("sellerReasons", log.sellerReasons());
        }
        ledger.append(agent.userId(), "ATTEMPT_DECIDED", payload);
        return new GateResult(HttpStatus.OK, new AttemptResponse(attemptId, state, failedCode, reason,
                remaining(mandateId, now)));
    }

    Long remaining(UUID mandateId, Instant now) {
        return mandates.find(mandateId)
                .map(m -> Math.max(0, m.weeklyLimitPaise() - mandates.spent(m.id(), IstWeek.periodStart(now))))
                .orElse(null);
    }

    private static void validateShape(String key, AttemptRequest r) {
        if (key == null || !IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw TrustProblem.badRequest("Idempotency-Key must be 8 to 64 characters of A-Z, a-z, 0-9, '_' or '-'.");
        }
        if (r == null) {
            throw TrustProblem.badRequest("Request body is required.");
        }
        List<String> problems = new java.util.ArrayList<>();
        if (r.mandateId() == null || !UUID_TEXT.matcher(r.mandateId()).matches()) problems.add("mandateId");
        if (r.snapshotId() == null || !UUID_TEXT.matcher(r.snapshotId()).matches()) problems.add("snapshotId");
        if (r.snapshotHash() == null || !HASH_HEX.matcher(r.snapshotHash()).matches()) problems.add("snapshotHash");
        if (r.amountPaise() == null || r.amountPaise() < 1 || r.amountPaise() > MAX_AMOUNT) problems.add("amountPaise");
        if (r.currency() == null || !CURRENCY.matcher(r.currency()).matches()) problems.add("currency");
        if (r.nonce() == null || !AgentRequestAuth.NONCE.matcher(r.nonce()).matches()) problems.add("nonce");
        if (r.timestamp() == null || r.timestamp() < 0 || r.timestamp() > 99_999_999_999L) problems.add("timestamp");
        if (!problems.isEmpty()) {
            throw TrustProblem.badRequest("Invalid or missing fields: " + String.join(", ", problems)
                    + ". UUIDs and hashes are lowercase; amountPaise is a positive integer; timestamp is Unix seconds.");
        }
    }
}
