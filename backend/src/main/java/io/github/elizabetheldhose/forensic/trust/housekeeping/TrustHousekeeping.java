package io.github.elizabetheldhose.forensic.trust.housekeeping;

import io.github.elizabetheldhose.forensic.trust.agent.AgentRequestAuth;
import io.github.elizabetheldhose.forensic.trust.attempt.AttemptApprovalService;
import io.github.elizabetheldhose.forensic.trust.attempt.AttemptRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Periodic InstantTrust cleanup (scheduling is switched on by {@link HousekeepingScheduling}):
 * <ul>
 *   <li>deletes {@code used_nonce} rows older than {@code limely.trust.nonce-retention} (10 min);</li>
 *   <li>expires NEEDS_USER attempts that waited 24 hours, one transaction per attempt.</li>
 * </ul>
 * Both are safe to run on several instances at once: the DELETE is idempotent, and expiring is a
 * conditional UPDATE that only one transaction can win.
 */
@Slf4j
@Component
public class TrustHousekeeping {
    /** A nonce must be remembered for at least 2 x the timestamp window; see {@link AgentRequestAuth}. */
    static final Duration MIN_NONCE_RETENTION = AgentRequestAuth.MAX_SKEW.multipliedBy(2);
    private static final int EXPIRY_BATCH = 200;

    private final AgentRequestAuth auth;
    private final AttemptRepository attempts;
    private final AttemptApprovalService approvals;
    private final Clock clock;
    private final Duration nonceRetention;

    public TrustHousekeeping(AgentRequestAuth auth, AttemptRepository attempts, AttemptApprovalService approvals,
                             Clock clock, @Value("${limely.trust.nonce-retention:PT10M}") Duration nonceRetention) {
        if (nonceRetention.compareTo(MIN_NONCE_RETENTION) < 0) {
            throw new IllegalStateException("limely.trust.nonce-retention must be at least " + MIN_NONCE_RETENTION
                    + ", or a replay could pass the timestamp check after its nonce is forgotten");
        }
        this.auth = auth;
        this.attempts = attempts;
        this.approvals = approvals;
        this.clock = clock;
        this.nonceRetention = nonceRetention;
    }

    @Scheduled(initialDelayString = "${limely.trust.housekeeping.interval:PT1M}",
            fixedDelayString = "${limely.trust.housekeeping.interval:PT1M}")
    public void run() {
        try {
            purgeNonces();
            expirePendingAttempts();
        } catch (RuntimeException failure) {
            // Never let one failed run stop future runs; the next run retries.
            log.warn("Trust housekeeping run failed: {}", failure.getClass().getSimpleName(), failure);
        }
    }

    /** @return the number of nonces deleted */
    public int purgeNonces() {
        int deleted = auth.purgeNoncesSeenBefore(clock.instant().minus(nonceRetention));
        if (deleted > 0) {
            log.info("Deleted {} used nonces older than {}", deleted, nonceRetention);
        }
        return deleted;
    }

    /** @return the number of attempts expired */
    public int expirePendingAttempts() {
        Instant cutoff = clock.instant().minus(AttemptApprovalService.PENDING_TTL);
        int expired = 0;
        for (UUID id : attempts.dueForExpiry(cutoff, EXPIRY_BATCH)) {
            if (approvals.expireIfDue(id)) {
                expired++;
            }
        }
        if (expired > 0) {
            log.info("Expired {} payment attempts that waited more than {}", expired,
                    AttemptApprovalService.PENDING_TTL);
        }
        return expired;
    }
}
