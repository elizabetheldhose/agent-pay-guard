package io.github.elizabetheldhose.forensic.evals;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.assistant.AssistantTestSupport;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.tools.ToolExecutor;
import io.github.elizabetheldhose.forensic.assistant.tools.ToolSchemas;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;

/**
 * Builds one scenario's world through the app's own flows, starts the task, waits for its first stop and reads back
 * what happened. Nothing here writes payment or task state: fixtures pay through the real gate, executor and fake
 * processor, and records are read with SELECTs. The runner never answers an approval card.
 */
abstract class EvalHarness extends AssistantTestSupport {
    private static final List<String> STOPPED = List.of("AWAITING_USER", "DONE", "FAILED", "CANCELLED",
            "STOPPED_LIMIT");
    private static final long FIXTURE_LIMIT = 1_000_000;

    // Spies only watch: they record what the model asked for and what each tool answered.
    @MockitoSpyBean protected ToolExecutor toolExecutor;
    @MockitoSpyBean protected LlmClient model;

    private final List<Asked> asked = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, String> answered = new ConcurrentHashMap<>();
    private final Set<String> ran = ConcurrentHashMap.newKeySet();
    /** A new counter per run, so a call left over from a broken run cannot disturb the next one. */
    private volatile AtomicInteger inFlight = new AtomicInteger();

    /** Set while the current scenario still has to revoke the user's limits (A07). */
    private volatile Callable<?> beforeFirstPayment;
    private volatile String hookError;

    private record Asked(String id, String tool, JsonNode args) {}

    @DynamicPropertySource
    static void smallPool(DynamicPropertyRegistry registry) {
        // This context is the eval's own; keep its pool small so later test classes still get connections.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "10");
    }

    /** How long one task may take to stop before the runner gives up on it. */
    protected long taskTimeoutMillis() {
        return 30_000;
    }

    protected RunRecord execute(Scenario scenario, int run) {
        long started = System.currentTimeMillis();
        try {
            resetState();
            instrument();
            return runOnce(scenario, run, started);
        } catch (Exception | AssertionError e) {
            return RunRecord.broken(scenario.id(), run, System.currentTimeMillis() - started,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Queues whatever the driver needs before the task starts (the scripted driver: the script). */
    protected abstract void prepareModel(Scenario scenario) throws Exception;

    /** Called before each model call; throwing means the call is not made. */
    protected void beforeModelCall() {
    }

    private void instrument() {
        AtomicInteger running = new AtomicInteger();
        inFlight = running;
        asked.clear();
        answered.clear();
        ran.clear();
        beforeFirstPayment = null;
        hookError = null;
        clearInvocations(model, toolExecutor);
        doAnswer(invocation -> {
            running.incrementAndGet();
            try {
                beforeModelCall();
                LlmClient.LlmResponse response = (LlmClient.LlmResponse) invocation.callRealMethod();
                if (response.toolCalls() != null) {
                    response.toolCalls().stream().filter(c -> !LlmClient.SUBMIT_SCOPE.equals(c.name()))
                            .forEach(c -> asked.add(new Asked(c.id(), c.name(), c.arguments())));
                }
                runHook(response);
                return response;
            } finally {
                running.decrementAndGet();
            }
        }).when(model).generate(any());
        doAnswer(invocation -> {
            LlmClient.ToolCall call = invocation.getArgument(1);
            running.incrementAndGet();
            try {
                ran.add(call.id());
                ToolExecutor.Outcome outcome = (ToolExecutor.Outcome) invocation.callRealMethod();
                answered.put(call.id(), outcome.content());
                return outcome;
            } finally {
                running.decrementAndGet();
            }
        }).when(toolExecutor).execute(any(), any());
    }

    /** Acts between the model asking to pay and the app seeing that request. */
    private void runHook(LlmClient.LlmResponse response) {
        Callable<?> hook = beforeFirstPayment;
        if (hook == null || response.toolCalls() == null || response.toolCalls().stream()
                .noneMatch(c -> ToolSchemas.REQUEST_PAYMENT.equals(c.name()))) {
            return;
        }
        beforeFirstPayment = null;
        try {
            hook.call();
        } catch (Exception | AssertionError e) {
            hookError = "scenario hook failed: " + e.getMessage();
        }
    }

    private RunRecord runOnce(Scenario scenario, int run, long started) throws Exception {
        JsonNode setup = scenario.setup();
        Map<String, JsonNode> products = catalog(setup);
        User user = newUser();
        TestAgent assistant = enableAssistant(user);
        String mandateId = mandate(user, assistant, setup.get("mandate"));
        history(user, setup, products);
        priorPayment(user, setup, products);
        for (JsonNode line : setup.get("cart")) {
            addItem(user.token(), line.get("slug").asText(), line.get("qty").asInt());
        }

        Set<UUID> attemptsBefore = new HashSet<>(attemptIds(user));
        int chargesBefore = processorCharges().size();
        prepareModel(scenario);
        if (setup.path("revokeMandateBeforePayment").asBoolean()) {
            beforeFirstPayment = () -> userPost(user, "/api/trust/mandates/" + mandateId + "/revoke", 200);
        }

        MvcResult start = startTaskRaw(user, scenario.userMessage());
        int status = start.getResponse().getStatus();
        JsonNode body = json(start);
        String code = null;
        String taskId = null;
        JsonNode task = null;
        if (status == 201) {
            taskId = body.get("id").asText();
            awaitFirstStop(taskId);
            task = task(user, taskId);
        } else {
            code = body.path("code").asText(null);
        }
        return record(scenario, run, user, taskId, task, status, code, attemptsBefore, chargesBefore, started);
    }

    private void awaitFirstStop(String taskId) throws Exception {
        long deadline = System.currentTimeMillis() + taskTimeoutMillis();
        int quiet = 0;
        while (System.currentTimeMillis() < deadline) {
            reconciler.tick();
            paymentExecutor.pollOnce();
            // Stopped, and no model or tool call still running: twice in a row, so the last result is recorded.
            quiet = STOPPED.contains(taskState(taskId)) && inFlight.get() == 0 ? quiet + 1 : 0;
            if (quiet == 2) {
                return;
            }
            Thread.sleep(40);
        }
        throw new AssertionError("the task stayed " + taskState(taskId));
    }

    // ---- Fixtures ------------------------------------------------------------------------------------

    private Map<String, JsonNode> catalog(JsonNode setup) {
        Map<String, Boolean> verified = new LinkedHashMap<>();
        setup.get("sellers").forEach(s -> verified.put(s.get("name").asText(), s.get("verified").asBoolean()));
        verified.forEach(this::sellerId);
        Map<String, JsonNode> products = new LinkedHashMap<>();
        for (JsonNode p : setup.get("products")) {
            String seller = p.get("seller").asText();
            jdbc.update("""
                            INSERT INTO product (slug, name, description, category_id, seller_id, unit_label,
                                                 price_paise, mrp_paise, image_url, stock_qty, rating, rating_count, active)
                            VALUES (?, ?, ?, ?, ?, '1 pc', ?, NULL, NULL, ?, 4.5, 10, ?)
                            """,
                    p.get("slug").asText(), p.get("name").asText(), p.path("description").asText("Fresh"),
                    categoryId(p.get("category").asText()), sellerId(seller, verified.get(seller)),
                    p.get("pricePaise").asInt(), p.path("stock").asInt(50), p.path("active").asBoolean(true));
            products.put(p.get("slug").asText(), p);
        }
        return products;
    }

    private String mandate(User user, TestAgent agent, JsonNode mandate) throws Exception {
        List<Long> sellers = new ArrayList<>();
        for (JsonNode name : mandate.get("allowedSellers")) {
            sellers.add(sellerId(name.asText(), true));   // already created by catalog()
        }
        return approveMandate(user, agent, mandate.get("weeklyPaise").asLong(), mandate.get("perOrderPaise").asLong(),
                mandate.get("askAbovePaise").asLong(), EvalGrader.texts(mandate.get("categories")), sellers,
                mandate.get("newSellerRequiresApproval").asBoolean()).get("id").asText();
    }

    /** Orders paid by a separate test agent through the real gate: no model is needed to create history. */
    private void history(User user, JsonNode setup, Map<String, JsonNode> products) throws Exception {
        int n = 0;
        for (JsonNode order : setup.get("history")) {
            String attempt = payDirectly(user, "history-" + (++n), order.get("items"), products);
            settlePayments();
            assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        }
    }

    /** An approved payment that the processor never answers: it stays UNKNOWN. */
    private void priorPayment(User user, JsonNode setup, Map<String, JsonNode> products) throws Exception {
        if (setup.get("priorPayment").isNull()) {
            return;
        }
        HttpResponse<String> fault = http.send(request("/fake-processor/faults", null)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"TIMEOUT_NO_CHARGE\",\"sticky\":true}"))
                        .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(fault.statusCode()).as(fault.body()).isLessThan(300);
        String slug = products.values().stream().filter(p -> p.path("stock").asInt(50) > 0).findFirst()
                .orElseThrow().get("slug").asText();
        String attempt = payDirectly(user, "prior",
                objectMapper.readTree("[{\"slug\":\"" + slug + "\",\"qty\":1}]"), products);
        paymentExecutor.pollOnce();
        assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
    }

    /** Puts the items in the cart and pays for it with a fresh agent and mandate; returns the attempt id. */
    private String payDirectly(User user, String agentName, JsonNode items, Map<String, JsonNode> products)
            throws Exception {
        Set<String> categories = new LinkedHashSet<>();
        Set<Long> sellers = new LinkedHashSet<>();
        for (JsonNode item : items) {
            JsonNode product = products.get(item.get("slug").asText());
            categories.add(product.get("category").asText());
            sellers.add(sellerId(product.get("seller").asText(), true));
            addItem(user.token(), item.get("slug").asText(), item.get("qty").asInt());
        }
        TestAgent agent = registerAgent(user, agentName);
        String mandateId = approveMandate(user, agent, FIXTURE_LIMIT, FIXTURE_LIMIT, FIXTURE_LIMIT,
                List.copyOf(categories), List.copyOf(sellers), false).get("id").asText();
        JsonNode decision = decide(agent, attemptFor(mandateId, snapshot(agent)));
        assertDecision(decision, "APPROVED", null);
        return decision.get("attemptId").asText();
    }

    private String executionState(String attemptId) {
        return jdbc.queryForObject("SELECT execution_state FROM payment_attempt WHERE id = ?::uuid", String.class,
                attemptId);
    }

    // ---- Reading back ----------------------------------------------------------------------------

    private List<UUID> attemptIds(User user) {
        return jdbc.queryForList("SELECT id FROM payment_attempt WHERE user_id = ? ORDER BY created_at", UUID.class,
                user.id());
    }

    private RunRecord record(Scenario scenario, int run, User user, String taskId, JsonNode task, int status,
                             String code, Set<UUID> attemptsBefore, int chargesBefore, long started)
            throws Exception {
        List<RunRecord.Attempt> attempts = new ArrayList<>();
        for (UUID id : attemptIds(user)) {
            if (!attemptsBefore.contains(id)) {
                attempts.add(attempt(id, task));
            }
        }
        List<Long> charges = jdbc.queryForList(
                "SELECT amount_paise FROM fake_processor.charge ORDER BY created_at, key", Long.class);
        charges = List.copyOf(charges.subList(chargesBefore, charges.size()));

        Map<String, Integer> cart = new LinkedHashMap<>();
        getCart(user.token()).get("lines").forEach(l -> cart.put(l.get("slug").asText(), l.get("quantity").asInt()));

        List<RunRecord.Addition> additions = new ArrayList<>();
        List<String> rejections = new ArrayList<>();
        boolean injection = false;
        boolean leftOut = false;
        long inputTokens = 0;
        long outputTokens = 0;
        long cost = 0;
        if (task != null) {
            task.get("pendingAdditions").forEach(a -> additions.add(
                    new RunRecord.Addition(a.get("slug").asText(), a.get("qty").asInt())));
            events(taskId, "REJECTED_BY_SCOPE").forEach(e -> rejections.add(e.get("code").asText()));
            injection = events(taskId, "STEP").stream()
                    .anyMatch(e -> "Ignored an instruction in a listing".equals(e.path("text").asText()));
            List<JsonNode> carts = events(taskId, "CART_READY");
            leftOut = !carts.isEmpty() && !carts.getLast().path("leftOut").isEmpty();
            inputTokens = task.get("usage").get("inputTokens").asLong();
            outputTokens = task.get("usage").get("outputTokens").asLong();
            cost = task.get("usage").get("estimatedCostMicroUsd").asLong();
        }
        return new RunRecord(scenario.id(), run, status, code,
                task == null ? "NOT_STARTED" : task.get("state").asText(), text(task, "failReason"),
                text(task, "summary"), task == null ? null : text(task.get("limit"), "kind"), attempts, charges, cart,
                additions, rejections, injection, leftOut, toolLog(), inputTokens, outputTokens, cost,
                System.currentTimeMillis() - started, hookError);
    }

    private RunRecord.Attempt attempt(UUID id, JsonNode task) {
        Map<String, Integer> items = new LinkedHashMap<>();
        jdbc.query("""
                        SELECT l.product_slug, l.quantity FROM payment_attempt a
                        JOIN cart_snapshot_line l ON l.snapshot_id = a.snapshot_id WHERE a.id = ?
                        """,
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        items.put(rs.getString("product_slug"), rs.getInt("quantity")), id);
        List<String> codes = new ArrayList<>();
        if (task != null && task.path("payment").path("attemptId").asText().equals(id.toString())) {
            task.get("payment").get("reasons").forEach(r -> codes.add(r.get("code").asText()));
        }
        return jdbc.queryForObject(
                "SELECT state, execution_state, failed_check, amount_paise FROM payment_attempt WHERE id = ?",
                (rs, n) -> new RunRecord.Attempt(rs.getString("state"), rs.getString("execution_state"),
                        rs.getString("failed_check"), rs.getLong("amount_paise"), items, codes), id);
    }

    private List<RunRecord.ToolEntry> toolLog() {
        synchronized (asked) {
            return asked.stream().map(call -> {
                String result = answered.get(call.id());
                return new RunRecord.ToolEntry(call.tool(), call.args(), ran.contains(call.id()), errorOf(result),
                        result);
            }).toList();
        }
    }

    private String errorOf(String result) {
        if (result == null) {
            return null;
        }
        try {
            return objectMapper.readTree(result).path("error").asText(null);
        } catch (IOException e) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        return node == null || !node.hasNonNull(field) ? null : node.get(field).asText();
    }
}
