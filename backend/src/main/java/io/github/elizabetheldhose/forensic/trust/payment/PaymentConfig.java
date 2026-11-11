package io.github.elizabetheldhose.forensic.trust.payment;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableConfigurationProperties(PaymentProperties.class)
public class PaymentConfig {

    /**
     * Turns on the executor's {@code @Scheduled} poll. Tests set
     * {@code limely.payments.executor.enabled=false} and call {@link PaymentExecutor#pollOnce()}
     * themselves, so no background run races a test.
     */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "limely.payments.executor.enabled", havingValue = "true", matchIfMissing = true)
    static class Scheduling {
    }
}
