package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmCallException;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmResponse;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Usage;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.UUID;

/**
 * The only way the assistant calls the model. Every call is written to {@code assistant_llm_call}
 * (tokens as the provider reported them, cost at the prices configured now) and added to the task's totals,
 * including a call whose answer turned out to be unusable but was still billed.
 */
@Component
public class MeteredLlm {
    private final LlmClient llm;
    private final AssistantRepository repository;
    private final CostEstimator costs;
    private final AssistantProperties properties;
    private final Clock clock;

    public MeteredLlm(LlmClient llm, AssistantRepository repository, CostEstimator costs,
                      AssistantProperties properties, Clock clock) {
        this.llm = llm;
        this.repository = repository;
        this.costs = costs;
        this.properties = properties;
        this.clock = clock;
    }

    public LlmResponse call(UUID taskId, LlmRequest request) {
        try {
            LlmResponse response = llm.generate(request);
            record(taskId, request, response.usage());
            return response;
        } catch (LlmCallException e) {
            record(taskId, request, e.usage());
            throw e;
        }
    }

    private void record(UUID taskId, LlmRequest request, Usage usage) {
        AssistantProperties.Llm settings = properties.llm();
        repository.recordLlmCall(taskId, AssistantRepository.SOURCE_APP, request.phase().name(), settings.provider(),
                settings.bedrock() ? settings.modelId() : settings.provider(), usage.inputTokens(),
                usage.outputTokens(), costs.microUsd(usage.inputTokens(), usage.outputTokens()), clock.instant());
    }
}
