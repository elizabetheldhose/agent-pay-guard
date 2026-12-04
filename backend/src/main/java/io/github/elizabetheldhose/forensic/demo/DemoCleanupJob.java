package io.github.elizabetheldhose.forensic.demo;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Deletes demo users older than {@code limely.demo.user-ttl} (24 hours), a batch per run, one transaction per user.
 * Safe on several instances: a user another instance already deleted simply is not found.
 */
@Slf4j
@Component
@Profile("demo")
public class DemoCleanupJob {
    private final DemoUserRepository users;
    private final DemoCleanupService cleanup;
    private final DemoProperties properties;
    private final Clock clock;

    public DemoCleanupJob(DemoUserRepository users, DemoCleanupService cleanup, DemoProperties properties,
                          Clock clock) {
        this.users = users;
        this.cleanup = cleanup;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${limely.demo.cleanup-interval:PT10M}",
            fixedDelayString = "${limely.demo.cleanup-interval:PT10M}")
    public void scheduled() {
        if (!properties.cleanupEnabled()) {
            return;
        }
        try {
            run();
        } catch (RuntimeException failure) {
            log.warn("Demo cleanup run failed: {}", failure.getClass().getSimpleName(), failure);
        }
    }

    /** @return how many demo users were deleted */
    public int run() {
        Instant cutoff = clock.instant().minus(properties.userTtl());
        List<Long> expired = users.expiredIds(cutoff, properties.cleanupBatch());
        int deleted = 0;
        for (long id : expired) {
            try {
                if (cleanup.deleteDemoUser(id)) {
                    deleted++;
                }
            } catch (RuntimeException failure) {
                log.warn("Could not delete demo user {}: {}", id, failure.getClass().getSimpleName());
            }
        }
        if (deleted > 0) {
            log.info("Deleted {} demo users older than {}", deleted, properties.userTtl());
        }
        return deleted;
    }
}
