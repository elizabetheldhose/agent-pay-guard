package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** A new assistant task does not start while the user has a payment that is not settled yet. */
class AssistantPaymentInProgressTest extends AssistantTestSupport {
    private static final String MESSAGE = "Your previous payment is still being confirmed.";

    @Test
    void aTaskIsRefusedWhileAPaymentIsUnresolvedAndStartsOnceItHasSettled() throws Exception {
        productOf("carrot", 10_000, "vegetables", "Limely Fresh");
        User user = newUser();
        assistantWithMandate(user, 1_000_000, 1_000_000, 1_000_000, List.of("vegetables"), true);
        // An unresolved payment of the user's own (through another agent, not through a task).
        TestAgent other = registerAgent(user, "Other helper");
        String otherMandate = simpleMandate(user, other, 1_000_000);
        addItem(user.token(), "carrot", 1);
        assertDecision(decide(other, attemptFor(otherMandate, snapshot(other))), "APPROVED", null);
        long tasksBefore = jdbc.queryForObject("SELECT count(*) FROM assistant_task", Long.class);
        long llmCallsBefore = jdbc.queryForObject("SELECT count(*) FROM assistant_llm_call", Long.class);

        MvcResult refused = startTaskRaw(user, "Please restock for me");

        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        JsonNode problem = json(refused);
        assertThat(problem.get("code").asText()).isEqualTo("payment_in_progress");
        assertThat(problem.get("detail").asText()).isEqualTo(MESSAGE);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_task", Long.class))
                .as("no task row and no baseline was created").isEqualTo(tasksBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_llm_call", Long.class))
                .as("the model was not called").isEqualTo(llmCallsBefore);

        settlePayments();
        JsonNode started = startTask(user, script(intent("SPECIFIC_ITEMS", "[{\"name\":\"carrot\",\"quantity\":1}]",
                "[\"vegetables\"]", 100_000), call("finish", "{\"summary\":\"done\"}")));
        assertThat(started.get("id").asText()).isNotBlank();
        // Let it finish, so no task thread is still working when the next test resets the database.
        assertThat(await(started.get("id").asText(), "DONE")).isEqualTo("DONE");
    }
}
