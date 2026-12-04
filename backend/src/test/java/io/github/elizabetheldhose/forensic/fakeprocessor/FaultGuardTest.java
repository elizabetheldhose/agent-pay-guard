package io.github.elizabetheldhose.forensic.fakeprocessor;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/** Fault injection is for local use only: it needs an explicit opt-in and never runs under a hosted profile. */
class FaultGuardTest {

    private static boolean allowed(boolean optedIn, String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return new FaultGuard(optedIn, environment).allowed();
    }

    @Test
    void faultsAreOffUnlessOptedIn() {
        assertThat(allowed(false, "dev")).isFalse();
        assertThat(allowed(false, "test")).isFalse();
        assertThat(allowed(false)).isFalse();
    }

    @Test
    void faultsAreAllowedLocallyAndInTestsWhenOptedIn() {
        assertThat(allowed(true, "dev")).isTrue();
        assertThat(allowed(true, "test")).isTrue();
    }

    @Test
    void aHostedProfileAlwaysWinsOverTheOptIn() {
        for (String hosted : new String[] {"demo", "prod", "production", "DEMO", "Prod"}) {
            assertThat(allowed(true, hosted)).as(hosted).isFalse();
            assertThat(allowed(true, "dev", hosted)).as("dev + " + hosted).isFalse();
            assertThat(allowed(true, hosted, "test")).as(hosted + " + test").isFalse();
        }
    }
}
