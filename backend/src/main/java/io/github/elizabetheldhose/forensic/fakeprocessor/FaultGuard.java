package io.github.elizabetheldhose.forensic.fakeprocessor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Decides whether the fake processor may misbehave. Hosted payments always succeed: fault injection is for local
 * development and tests only.
 *
 * <p>Fail closed: faults need BOTH the explicit opt-in {@code limely.fake-processor.faults.enabled=true} (default
 * false; only {@code application-dev.properties} and the test setup turn it on) AND no hosted profile
 * ({@code demo}, {@code prod}, {@code production}) among the active profiles. A hosted profile wins over the opt-in,
 * so even a stray setting cannot switch faults on there. When faults are not allowed, the fault endpoints answer 404,
 * a fault already stored in the database is ignored, and every charge is handled normally.</p>
 */
@Component
@Profile({"dev", "test", "demo"})
class FaultGuard {
    static final Set<String> HOSTED_PROFILES = Set.of("demo", "prod", "production");

    private final boolean optedIn;
    private final Environment environment;

    FaultGuard(@Value("${limely.fake-processor.faults.enabled:false}") boolean optedIn, Environment environment) {
        this.optedIn = optedIn;
        this.environment = environment;
    }

    boolean allowed() {
        if (!optedIn) {
            return false;
        }
        for (String profile : environment.getActiveProfiles()) {
            if (HOSTED_PROFILES.contains(profile.toLowerCase(java.util.Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }
}
