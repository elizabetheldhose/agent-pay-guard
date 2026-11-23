package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.assistant.llm.Script;
import io.github.elizabetheldhose.forensic.assistant.llm.ScriptedLlmClient;
import io.github.elizabetheldhose.forensic.assistant.task.TaskReconciler;
import io.github.elizabetheldhose.forensic.trust.TrustTestSupport;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Helpers for assistant tests. Only the scripted model is ever used. The background reconciler and the
 * payment executor are switched off in tests; {@link #await} drives both, so time stays under test control.
 */
public abstract class AssistantTestSupport extends TrustTestSupport {
    /** Absent when a test class runs another provider (the Ollama tests use a mock server instead). */
    @Autowired(required = false) protected ScriptedLlmClient llm;
    @Autowired protected TaskReconciler reconciler;
    @Autowired protected PaymentExecutor paymentExecutor;

    @BeforeEach
    void resetScripts() {
        if (llm != null) {
            llm.reset();
        }
    }

    // ---- Setup -------------------------------------------------------------------------------

    /** "Turn on Limely Assistant" for the user; returns an agent handle (no keys: the server holds them). */
    protected TestAgent enableAssistant(User user) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/assistant/enable").cookie(cookie(user.token()))).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return serverHeldAgent(UUID.fromString(json(result).get("agentId").asText()));
    }

    /** Enables the assistant and approves limits for it through the normal mandate flow. */
    protected TestAgent assistantWithMandate(User user, long weekly, long perOrder, long askAbove, List<String> categories,
                                             boolean newSellerApproval) throws Exception {
        TestAgent agent = enableAssistant(user);
        approveMandate(user, agent, weekly, perOrder, askAbove, categories, List.of(limelyFreshId()), newSellerApproval);
        return agent;
    }

    // ---- Scripts and tasks ---------------------------------------------------------------------

    protected static String intent(String mode, String requestedItemsJson, String categoriesJson, long maxTotal) {
        return "{\"mode\":\"" + mode + "\",\"requestedItems\":" + requestedItemsJson + ",\"allowedCategories\":"
                + categoriesJson + ",\"maxTotalPaise\":" + maxTotal + "}";
    }

    /** steps are JSON objects like {"tool":"get_cart","args":{}}. */
    protected Script script(String intentJson, String... steps) {
        return Script.parse(objectMapper, "{\"intent\":" + intentJson + ",\"steps\":[" + String.join(",", steps)
                + "],\"final\":\"All done.\"}");
    }

    protected static String call(String tool, String argsJson) {
        return "{\"tool\":\"" + tool + "\",\"args\":" + argsJson + "}";
    }

    protected static String add(String slug, int qty) {
        return call("add_to_cart", "{\"slug\":\"" + slug + "\",\"qty\":" + qty + "}");
    }

    protected MvcResult startTaskRaw(User user, String message) throws Exception {
        return mockMvc.perform(post("/api/assistant/tasks").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":" + objectMapper.writeValueAsString(message) + "}")).andReturn();
    }

    /** Queues the script for the next task, starts it and returns the created task JSON. */
    protected JsonNode startTask(User user, Script script) throws Exception {
        llm.enqueue(script);
        MvcResult result = startTaskRaw(user, "Please restock for me");
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        return json(result);
    }

    protected JsonNode task(User user, String taskId) throws Exception {
        return userGet(user, "/api/assistant/tasks/" + taskId);
    }

    protected String taskState(String taskId) {
        return jdbc.queryForObject("SELECT state FROM assistant_task WHERE id = ?::uuid", String.class, taskId);
    }

    /** Waits until the task is in one of the states, driving the reconciler and the payment executor. */
    protected String await(String taskId, String... states) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            reconciler.tick();
            paymentExecutor.pollOnce();
            String state = taskState(taskId);
            if (List.of(states).contains(state)) {
                return state;
            }
            Thread.sleep(40);
        }
        throw new AssertionError("Task " + taskId + " stayed " + taskState(taskId) + "; wanted " + List.of(states)
                + "; events " + eventTypes(taskId));
    }

    protected void awaitCondition(Supplier<Boolean> condition, String what) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.get()) {
                return;
            }
            Thread.sleep(40);
        }
        throw new AssertionError("Timed out waiting for " + what);
    }

    // ---- What the database says -----------------------------------------------------------------

    protected record Charge(String status) {}

    /** What the (fake) payment processor holds: one row per charge it was asked to make. */
    protected List<Charge> processorCharges() {
        return jdbc.query("SELECT status FROM fake_processor.charge ORDER BY created_at, key",
                (rs, n) -> new Charge(rs.getString("status")));
    }

    protected List<String> eventTypes(String taskId) {
        return jdbc.queryForList("SELECT type FROM assistant_task_event WHERE task_id = ?::uuid ORDER BY seq",
                String.class, taskId);
    }

    protected List<JsonNode> events(String taskId, String type) {
        return jdbc.queryForList("SELECT data_json FROM assistant_task_event WHERE task_id = ?::uuid AND type = ? ORDER BY seq",
                String.class, taskId, type).stream().map(text -> {
            try {
                return objectMapper.readTree(text);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }).toList();
    }

    protected List<String> ledgerTypes(User who) {
        return jdbc.queryForList("SELECT type FROM ledger_entry WHERE user_id = ? ORDER BY seq", String.class, who.id());
    }

    protected int cartQuantity(User user, String slug) throws Exception {
        for (JsonNode line : getCart(user.token()).get("lines")) {
            if (slug.equals(line.get("slug").asText())) {
                return line.get("quantity").asInt();
            }
        }
        return 0;
    }

    protected void assertLedgerValid(User who) throws Exception {
        JsonNode verification = userGet(who, "/api/trust/ledger/verify");
        assertThat(verification.get("valid").asBoolean()).as(verification.toString()).isTrue();
    }

    // ---- Real HTTP as the signed-in user (SSE) -----------------------------------------------------

    protected HttpResponse<String> userHttpGet(User user, String path, String lastEventId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + path))
                .timeout(java.time.Duration.ofSeconds(30)).header("Cookie", COOKIE + "=" + user.token());
        if (lastEventId != null) {
            builder.header("Last-Event-ID", lastEventId);
        }
        return http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    protected MvcResult userPostRaw(User user, String path) throws Exception {
        return mockMvc.perform(post(path).cookie(cookie(user.token()))).andReturn();
    }

    protected MvcResult userGetRaw(User user, String path) throws Exception {
        return mockMvc.perform(get(path).cookie(cookie(user.token()))).andReturn();
    }
}
