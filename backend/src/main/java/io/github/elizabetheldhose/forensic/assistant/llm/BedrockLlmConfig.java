package io.github.elizabetheldhose.forensic.assistant.llm;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

/**
 * Only exists when {@code limely.assistant.llm.provider=bedrock}, so tests and the default run never build
 * an AWS client. Same region setting and the same default credential chain as AwsConfig; no keys anywhere.
 * This is a separate synchronous client because the agent loop blocks on each model call; the async client
 * AwsConfig builds is for the RAG service's streaming.
 */
@Configuration
@ConditionalOnProperty(name = "limely.assistant.llm.provider", havingValue = "bedrock")
public class BedrockLlmConfig {

    @Bean
    public BedrockRuntimeClient assistantBedrockRuntimeClient(AssistantProperties properties,
                                                              @Value("${aws.region:ap-south-1}") String awsRegion) {
        String region = properties.llm().region().isBlank() ? awsRegion : properties.llm().region();
        return BedrockRuntimeClient.builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.create())
                .httpClientBuilder(ApacheHttpClient.builder())
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallTimeout(properties.maxDuration())
                        .build())
                .build();
    }

    @Bean
    public BedrockLlmClient bedrockLlmClient(BedrockRuntimeClient assistantBedrockRuntimeClient,
                                             AssistantProperties properties,
                                             com.fasterxml.jackson.databind.ObjectMapper json) {
        return new BedrockLlmClient(assistantBedrockRuntimeClient, properties.llm().modelId(),
                properties.llm().maxOutputTokens(), json);
    }
}
