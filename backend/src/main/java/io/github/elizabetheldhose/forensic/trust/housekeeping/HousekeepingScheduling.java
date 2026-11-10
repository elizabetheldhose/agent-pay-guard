package io.github.elizabetheldhose.forensic.trust.housekeeping;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} methods. Tests set {@code limely.trust.housekeeping.enabled=false}
 * and call {@link TrustHousekeeping} directly, so no background run races a test.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "limely.trust.housekeeping.enabled", havingValue = "true", matchIfMissing = true)
public class HousekeepingScheduling {
}
