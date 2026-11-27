package io.github.elizabetheldhose.forensic.assistant;

import io.github.elizabetheldhose.forensic.assistant.llm.BedrockLlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Usage;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmCallException;
import io.github.elizabetheldhose.forensic.assistant.llm.ScriptedLlmClient;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.LlmCallRow;
import io.github.elizabetheldhose.forensic.assistant.task.CostEstimator;
import io.github.elizabetheldhose.forensic.assistant.task.MeteredLlm;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Every model call is stored; the task's totals are exactly the sum of its calls. */
class AssistantUsageLoggingTest extends AssistantTestSupport {
    @Autowired AssistantRepository repository;
    @Autowired CostEstimator costs;
    @Autowired AssistantProperties properties;
    @Autowired ApplicationContext context;
    @Autowired MeteredLlm metered;
    @Autowired io.github.elizabetheldhose.forensic.assistant.task.Sleeper sleeper;
    @Autowired LlmClient configuredClient;

    @Test
    void eachCallIsStoredAndTheTaskTotalsAreTheirSum() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        assistantWithMandate(user, 500_000, 500_000, 500_000, List.of("vegetables"), true);
        String id = startTask(user, script(intent("SPECIFIC_ITEMS", "[{\"name\":\"carrot\",\"quantity\":1}]",
                "[\"vegetables\"]", 50_000),
                call("get_usual_items", "{}"),
                call("search_products", "{\"query\":\"carrot\"}"),
                add("carrot", 1),
                call("request_payment", "{}"),
                call("finish", "{\"summary\":\"done\"}"))).get("id").asText();
        assertThat(await(id, "DONE")).isEqualTo("DONE");

        List<LlmCallRow> calls = repository.llmCalls(UUID.fromString(id));
        assertThat(calls.size()).isGreaterThanOrEqualTo(2);
        // Numbered in order from 1; the first is the intent step, the rest are the agent's.
        for (int i = 0; i < calls.size(); i++) {
            assertThat(calls.get(i).seq()).isEqualTo(i + 1);
            assertThat(calls.get(i).source()).isEqualTo("APP");
            assertThat(calls.get(i).inputTokens()).isPositive();
            assertThat(calls.get(i).costMicroUsd()).isEqualTo(
                    costs.microUsd(calls.get(i).inputTokens(), calls.get(i).outputTokens()));
        }
        assertThat(calls.get(0).phase()).isEqualTo("INTENT");
        assertThat(calls.subList(1, calls.size())).allMatch(c -> c.phase().equals("AGENT"));

        var totals = jdbc.queryForMap("SELECT input_tokens, output_tokens, est_cost_micro_usd FROM assistant_task WHERE id = ?::uuid", id);
        assertThat(((Number) totals.get("input_tokens")).longValue()).isEqualTo(calls.stream().mapToLong(LlmCallRow::inputTokens).sum());
        assertThat(((Number) totals.get("output_tokens")).longValue()).isEqualTo(calls.stream().mapToLong(LlmCallRow::outputTokens).sum());
        assertThat(((Number) totals.get("est_cost_micro_usd")).longValue()).isEqualTo(calls.stream().mapToLong(LlmCallRow::costMicroUsd).sum());

        // The database only accepts APP or EVAL as a call's source.
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO assistant_llm_call (task_id, seq, source, phase, provider, model_id, input_tokens,
                                                output_tokens, cost_micro_usd, created_at)
                VALUES (?::uuid, 99, 'OTHER', 'AGENT', 'x', 'x', 1, 1, 1, now())""", id))
                .isInstanceOf(Exception.class);
    }

    @Test
    void aBilledButUnusableCallIsStillRecorded() throws Exception {
        User user = newUser();
        assistantWithMandate(user, 500_000, 500_000, 500_000, List.of("vegetables"), true);
        // A real task row is needed for the foreign key; the model call itself is replaced by one that fails.
        String id = startTask(user, script(intent("SPECIFIC_ITEMS", "[{\"name\":\"carrot\",\"quantity\":1}]",
                "[\"vegetables\"]", 50_000), call("finish", "{\"summary\":\"done\"}"))).get("id").asText();
        await(id, "DONE", "FAILED");
        int before = repository.llmCalls(UUID.fromString(id)).size();

        LlmClient failing = request -> {
            throw new LlmCallException("cut off", new Usage(300, 1024));
        };
        MeteredLlm meteredFailing = new MeteredLlm(failing, repository, costs, properties, limits, sleeper, clock,
                new io.github.elizabetheldhose.forensic.assistant.task.LlmCallSource());
        assertThatThrownBy(() -> meteredFailing.call(UUID.fromString(id),
                new LlmRequest(LlmClient.Phase.AGENT, id, "s", List.of(), List.of(), java.util.Map.of())))
                .isInstanceOf(LlmCallException.class);

        List<LlmCallRow> calls = repository.llmCalls(UUID.fromString(id));
        assertThat(calls).hasSize(before + 1);
        LlmCallRow last = calls.getLast();
        assertThat(last.inputTokens()).isEqualTo(300);
        assertThat(last.outputTokens()).isEqualTo(1024);
        assertThat(last.costMicroUsd()).isEqualTo(costs.microUsd(300, 1024));
    }

    @Test
    void theDefaultProviderIsScriptedAndNoBedrockClientExists() {
        assertThat(properties.llm().provider()).isEqualTo("scripted");
        assertThat(configuredClient).isInstanceOf(ScriptedLlmClient.class);
        assertThat(context.getBeansOfType(BedrockLlmClient.class)).isEmpty();
        assertThat(context.getBeansOfType(software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient.class)).isEmpty();
    }
}
