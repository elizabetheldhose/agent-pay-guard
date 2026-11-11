package io.github.elizabetheldhose.forensic.assistant;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableConfigurationProperties(AssistantProperties.class)
public class AssistantConfig {

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "limely.assistant.reconciler-enabled", havingValue = "true", matchIfMissing = true)
    static class Scheduling {
    }
}
