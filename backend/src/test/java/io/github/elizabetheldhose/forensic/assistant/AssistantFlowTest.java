package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Enable, mandate, task, gate and payment: the assistant end to end, scripted model only. */
class AssistantFlowTest extends AssistantTestSupport {
    private static final String VEG = "[\"vegetables\"]";
    private static final String CARROT = "[{\"name\":\"carrot\",\"quantity\":1}]";

    private String carrotScript(User user, long max) throws Exception {
        return startTask(user, script(intent("SPECIFIC_ITEMS", CARROT, VEG, max),
                call("get_usual_items", "{}"),
                call("search_products", "{\"query\":\"carrot\"}"),
                add("carrot", 1),
                call("request_payment", "{}"),
                call("finish", "{\"summary\":\"done\"}"))).get("id").asText();
    }

    @Test
    void enableMandateTaskPaidThroughTheExecutor() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        TestAgent assistant = assistantWithMandate(user, 500_000, 500_000, 500_000, List.of("vegetables"), true);

        String id = carrotScript(user, 50_000);
        assertThat(await(id, "DONE")).isEqualTo("DONE");

        // The payment went through the real gate and the executor, exactly once.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_attempt WHERE agent_id = ?::uuid AND state = 'APPROVED' "
                + "AND execution_state = 'SUCCEEDED'", Long.class, assistant.id().toString())).isEqualTo(1L);
        assertThat(processorCharges()).hasSize(1);
        assertThat(processorCharges().get(0).status()).isEqualTo("SUCCEEDED");
        // The amount is the server's own snapshot total.
        assertThat(jdbc.queryForObject("""
                SELECT pa.amount_paise = s.total_paise AND s.total_paise = ? FROM payment_attempt pa
                JOIN cart_snapshot s ON s.id = pa.snapshot_id""", Boolean.class, ONE_ITEM_TOTAL)).isTrue();

        List<String> events = eventTypes(id);
        assertThat(events).startsWith("STARTED").contains("STEP", "CART_READY", "PAYMENT", "DONE");
        assertThat(events.indexOf("CART_READY")).isLessThan(events.lastIndexOf("PAYMENT"));
        assertThat(events.getLast()).isEqualTo("DONE");
        assertThat(events(id, "PAYMENT").getLast().get("executionState").asText()).isEqualTo("SUCCEEDED");

        JsonNode done = task(user, id);
        assertThat(done.get("state").asText()).isEqualTo("DONE");
        assertThat(done.get("summary").asText()).contains("Paid").contains("Carrot x1");
        assertThat(done.get("usage").get("inputTokens").asLong()).isPositive();
        long expectedCost = Math.round(done.get("usage").get("inputTokens").asLong() * 3.0
                + done.get("usage").get("outputTokens").asLong() * 15.0);
        assertThat(done.get("usage").get("estimatedCostMicroUsd").asLong()).isEqualTo(expectedCost);

        assertThat(ledgerTypes(user)).contains("AGENT_REGISTERED", "MANDATE_CREATED", "TASK_STARTED",
                "ATTEMPT_DECIDED", "TASK_FINISHED");
        assertLedgerValid(user);
    }

    @Test
    void enableIsIdempotentAndTheAgentIsManagedInTheRegistry() throws Exception {
        User user = newUser();
        TestAgent first = enableAssistant(user);
        TestAgent second = enableAssistant(user);
        assertThat(second.id()).isEqualTo(first.id());

        JsonNode agents = userGet(user, "/api/trust/agents");
        assertThat(agents).hasSize(1);
        assertThat(agents.get(0).get("managed").asBoolean()).isTrue();
        assertThat(agents.get(0).get("name").asText()).isEqualTo("Limely Assistant");
        assertThat(jdbc.queryForObject("SELECT managed FROM agent_key WHERE agent_id = ?::uuid", Boolean.class,
                first.id().toString())).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM agent_private_key", Long.class)).isEqualTo(1L);

        // A revoked assistant can be turned on again with a fresh key.
        userPost(user, "/api/trust/agents/" + first.id() + "/revoke", 200);
        TestAgent third = enableAssistant(user);
        assertThat(third.id()).isNotEqualTo(first.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM agent_private_key", Long.class)).isEqualTo(2L);
    }

    @Test
    void guestsAndSignedInUsersWithoutLimitsCannotStartTasks() throws Exception {
        MvcResult guest = mockMvc.perform(post("/api/assistant/enable")).andReturn();
        assertThat(guest.getResponse().getStatus()).isEqualTo(401);

        User user = newUser();
        // Not enabled yet.
        assertThat(startTaskRaw(user, "hello").getResponse().getStatus()).isEqualTo(409);
        enableAssistant(user);
        // Enabled but no approved limits.
        MvcResult noLimits = startTaskRaw(user, "hello");
        assertThat(noLimits.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(noLimits).get("code").asText()).isEqualTo("no_active_mandate");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_task", Long.class)).isZero();
    }

    @Test
    void theDemoEndpointDoesNotExistUnlessTheDevDemoIsOn() throws Exception {
        User user = newUser();
        enableAssistant(user);
        assertThat(userPostRaw(user, "/api/assistant/tasks/dev-demo").getResponse().getStatus()).isEqualTo(404);
        assertThat(userGet(user, "/api/assistant/status").get("devDemo").asBoolean()).isFalse();
    }

    @Test
    void aGateNeedsUserDecisionPausesTheTaskAndTheExistingApproveEndpointFinishesIt() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        // askAbove below the cart total: the gate asks the user.
        assistantWithMandate(user, 500_000, 500_000, 5_000, List.of("vegetables"), true);

        String id = carrotScript(user, 50_000);
        assertThat(await(id, "AWAITING_USER")).isEqualTo("AWAITING_USER");
        JsonNode waiting = task(user, id);
        assertThat(waiting.get("attemptId").isNull()).isFalse();
        assertThat(events(id, "PAYMENT").getLast().get("gateState").asText()).isEqualTo("NEEDS_USER");
        assertThat(processorCharges()).isEmpty();

        userPost(user, "/api/trust/attempts/" + waiting.get("attemptId").asText() + "/approve", 200);
        assertThat(await(id, "DONE")).isEqualTo("DONE");
        assertThat(processorCharges()).hasSize(1);
        assertLedgerValid(user);
    }

    @Test
    void decliningTheGateQuestionFailsTheTaskAndNothingIsCharged() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        assistantWithMandate(user, 500_000, 500_000, 5_000, List.of("vegetables"), true);

        String id = carrotScript(user, 50_000);
        await(id, "AWAITING_USER");
        String attempt = task(user, id).get("attemptId").asText();
        userPost(user, "/api/trust/attempts/" + attempt + "/decline", 200);

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(task(user, id).get("failReason").asText()).contains("declined");
        assertThat(processorCharges()).isEmpty();
    }

    @Test
    void aGateRejectionIsReportedBackToTheModelAndFailsTheTask() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        assistantWithMandate(user, 500_000, 500_000, 500_000, List.of("vegetables"), true);
        String mandateId = jdbc.queryForObject("SELECT id FROM mandate", String.class);
        // The user revokes the limits while the assistant is mid-task: the gate (not the tool) refuses.
        llm.setBeforeAgentCall(index -> {
            if (index == 3) {
                try {
                    userPost(user, "/api/trust/mandates/" + mandateId + "/revoke", 200);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }
        });

        String id = carrotScript(user, 50_000);
        assertThat(await(id, "FAILED")).isEqualTo("FAILED");

        assertThat(task(user, id).get("failReason").asText()).contains("blocked by InstantTrust");
        assertThat(events(id, "PAYMENT").getLast().get("gateState").asText()).isEqualTo("REJECTED");
        // The model was told the decision.
        boolean told = llm.recorded().stream().flatMap(r -> r.messages().stream())
                .anyMatch(m -> m.text() != null && m.text().contains("\"ok\":false") && m.text().contains("failed_check"));
        assertThat(told).isTrue();
        assertThat(processorCharges()).isEmpty();
    }

    @Test
    void eventsAreStoredReplayedInOrderAndResumableByLastEventId() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        assistantWithMandate(user, 500_000, 500_000, 500_000, List.of("vegetables"), true);
        String id = carrotScript(user, 50_000);
        await(id, "DONE");

        HttpResponse<String> all = userHttpGet(user, "/api/assistant/tasks/" + id + "/events", null);
        assertThat(all.statusCode()).isEqualTo(200);
        assertThat(all.headers().firstValue("Content-Type").orElse("")).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
        List<Integer> ids = sseIds(all.body());
        assertThat(ids).isNotEmpty().isSorted();
        assertThat(ids.getFirst()).isEqualTo(1);
        assertThat(ids).hasSize(eventTypes(id).size());
        assertThat(all.body()).contains("event:STARTED").contains("event:CART_READY").contains("event:DONE");

        HttpResponse<String> rest = userHttpGet(user, "/api/assistant/tasks/" + id + "/events", "3");
        assertThat(sseIds(rest.body())).allMatch(n -> n > 3).hasSize(ids.size() - 3);

        // Someone else's task is a plain 404; a guest gets 401.
        User other = newUser();
        assertThat(userHttpGet(other, "/api/assistant/tasks/" + id + "/events", null).statusCode()).isEqualTo(404);
        assertThat(userGetRaw(other, "/api/assistant/tasks/" + id).getResponse().getStatus()).isEqualTo(404);
        assertThat(http.send(java.net.http.HttpRequest.newBuilder(
                java.net.URI.create("http://localhost:" + port + "/api/assistant/tasks/" + id + "/events")).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
    }

    private static List<Integer> sseIds(String body) {
        List<Integer> ids = new ArrayList<>();
        Matcher matcher = Pattern.compile("(?m)^id:\\s?(\\d+)\\s*$").matcher(body);
        while (matcher.find()) {
            ids.add(Integer.parseInt(matcher.group(1)));
        }
        return ids;
    }
}
