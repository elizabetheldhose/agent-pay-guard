package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmResponse;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Phase;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Usage;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A task's model calls are recorded and budgeted under whatever {@link LlmCallSource} says. */
class LlmCallSourceTest {
    private final UUID taskId = UUID.randomUUID();
    private final AssistantRepository repository = mock(AssistantRepository.class);
    private final LlmLimits limits = mock(LlmLimits.class);
    private final LlmRequest request = new LlmRequest(Phase.AGENT, taskId.toString(), "s", List.of(), List.of(), Map.of());

    private MeteredLlm metered(LlmCallSource source) {
        AssistantProperties properties = mock(AssistantProperties.class);
        when(properties.llm()).thenReturn(new AssistantProperties.Llm("scripted", "", "", 1024));
        when(limits.caps()).thenReturn(new LlmLimits.Caps(12, 60_000, Duration.ofSeconds(90), 1,
                Duration.ofSeconds(5), Duration.ZERO, Duration.ZERO));
        when(limits.contextGuardTokens()).thenReturn(OptionalLong.empty());
        when(limits.budgetZone()).thenReturn(ZoneOffset.UTC);
        when(limits.dailyBudgetMicroUsd()).thenReturn(100L);
        when(repository.appCostMicroUsd(any(), any())).thenReturn(100L);   // today's budget is already spent
        when(repository.find(taskId)).thenReturn(Optional.of(mock(AssistantRepository.TaskRow.class)));
        LlmClient client = r -> new LlmResponse(List.of(), "ok", new Usage(1, 1));
        return new MeteredLlm(client, repository, mock(CostEstimator.class), properties, limits, mock(Sleeper.class),
                Clock.systemUTC(), source);
    }

    @Test
    void theApplicationCallsAsAppAndTheDailyBudgetApplies() {
        assertThat(new LlmCallSource().current()).isEqualTo("APP");
        assertThatThrownBy(() -> metered(new LlmCallSource()).call(taskId, request))
                .isInstanceOf(LimitReachedException.class);
    }

    @Test
    void anEvalSourceIsRecordedAsEvalAndStaysOutOfTheAppBudget() {
        LlmCallSource eval = new LlmCallSource() {
            @Override
            public String current() {
                return AssistantRepository.SOURCE_EVAL;
            }
        };
        metered(eval).call(taskId, request);
        verify(repository).recordLlmCall(eq(taskId), eq("EVAL"), eq("AGENT"), anyString(), anyString(), anyLong(),
                anyLong(), anyLong(), any(), anyBoolean());
    }
}
