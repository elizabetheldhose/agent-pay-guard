package io.github.elizabetheldhose.forensic.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResetGuardTest {
    @Test
    void theResetOnlyRunsAgainstTheTestContainer() {
        assertThatCode(() -> IntegrationTestSupport.requireThrowawayDatabase(TestContainers.POSTGRES.getJdbcUrl()))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> IntegrationTestSupport.requireThrowawayDatabase(
                "jdbc:postgresql://localhost:5432/limely")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> IntegrationTestSupport.requireThrowawayDatabase(null))
                .isInstanceOf(IllegalStateException.class);
    }
}
