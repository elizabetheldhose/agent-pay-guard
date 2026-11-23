package io.github.elizabetheldhose.forensic.assistant.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.task.LlmLimits;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;
import java.time.Duration;

/** Only exists when {@code limely.assistant.llm.provider=ollama}, so the default run never builds this client. */
@Configuration
@ConditionalOnProperty(name = "limely.assistant.llm.provider", havingValue = "ollama")
public class OllamaLlmConfig {

    @Bean
    public OllamaLlmClient ollamaLlmClient(AssistantProperties properties, LlmLimits limits, ObjectMapper json) {
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        return new OllamaLlmClient(http, properties.llm().ollama(), properties.llm().modelId(),
                properties.llm().maxOutputTokens(), () -> limits.caps().callTimeout(), json);
    }
}
