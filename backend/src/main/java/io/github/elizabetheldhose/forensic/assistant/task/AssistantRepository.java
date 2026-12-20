package io.github.elizabetheldhose.forensic.assistant.task;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/** Plain SQL for assistant tasks, baselines, pending additions and the event log. */
@Repository
public class AssistantRepository {
    public static final List<String> TERMINAL = List.of("DONE", "FAILED", "CANCELLED", "STOPPED_LIMIT");
    public static final List<String> ACTIVE = List.of("RUNNING", "AWAITING_USER", "PAYING");

    private final NamedParameterJdbcTemplate jdbc;

    public AssistantRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record TaskRow(UUID id, long userId, UUID agentId, UUID mandateId, String message, String state,
                          String scopeJson, Long maxTotalPaise, UUID attemptId, boolean paymentRequested,
                          String paymentSig, int toolCalls, long inputTokens, long outputTokens, long costMicroUsd,
                          String summary, String failReason, Instant createdAt, int modelCalls, int paymentRequests,
                          long activeMs, Instant runningSince, String limitKind, Long limitValue,
                          Long limitObserved) {}

    public record AdditionRow(UUID id, UUID taskId, long productId, String slug, String name, int quantity,
                              int pricePaise, String sellerName, String reason, String state) {}

    public record EventRow(UUID taskId, int seq, String type, String dataJson, Instant createdAt) {}

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static final RowMapper<TaskRow> TASK = (rs, n) -> new TaskRow(rs.getObject("id", UUID.class),
            rs.getLong("user_id"), rs.getObject("agent_id", UUID.class), rs.getObject("mandate_id", UUID.class),
            rs.getString("message"), rs.getString("state"), rs.getString("scope_json"),
            (Long) rs.getObject("max_total_paise"), rs.getObject("attempt_id", UUID.class),
            rs.getBoolean("payment_requested"), rs.getString("payment_sig"), rs.getInt("tool_calls"),
            rs.getLong("input_tokens"), rs.getLong("output_tokens"), rs.getLong("est_cost_micro_usd"),
            rs.getString("summary"), rs.getString("fail_reason"), instant(rs, "created_at"),
            rs.getInt("model_calls"), rs.getInt("payment_requests"), rs.getLong("active_ms"),
            rs.getObject("running_since", OffsetDateTime.class) == null ? null : instant(rs, "running_since"),
            rs.getString("limit_kind"), (Long) rs.getObject("limit_value"), (Long) rs.getObject("limit_observed"));

    private static final RowMapper<AdditionRow> ADDITION = (rs, n) -> new AdditionRow(rs.getObject("id", UUID.class),
            rs.getObject("task_id", UUID.class), rs.getLong("product_id"), rs.getString("slug"),
            rs.getString("name"), rs.getInt("quantity"), rs.getInt("price_paise"), rs.getString("seller_name"),
            rs.getString("reason"), rs.getString("state"));

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    // ---- Tasks ------------------------------------------------------------------------------

    /** @throws DuplicateKeyException if the user already has an unfinished task */
    public void insertTask(UUID id, long userId, UUID agentId, UUID mandateId, String message, Instant now) {
        // A new task is RUNNING from the start, so its first active segment begins now.
        jdbc.update("""
                        INSERT INTO assistant_task (id, user_id, agent_id, mandate_id, message, state, created_at,
                                                    updated_at, running_since)
                        VALUES (:id, :userId, :agentId, :mandateId, :message, 'RUNNING', :now, :now, :now)
                        """,
                new MapSqlParameterSource("id", id).addValue("userId", userId).addValue("agentId", agentId)
                        .addValue("mandateId", mandateId).addValue("message", message).addValue("now", utc(now)));
    }

    private static final String TASK_COLUMNS = """
            id, user_id, agent_id, mandate_id, message, state, scope_json, max_total_paise, attempt_id,
            payment_requested, payment_sig, tool_calls, input_tokens, output_tokens, est_cost_micro_usd,
            summary, fail_reason, created_at, model_calls, payment_requests, active_ms, running_since,
            limit_kind, limit_value, limit_observed""";

    /**
     * The two SET fragments that keep active time right on every state change (they read the row's OLD values).
     * Leaving RUNNING closes the current segment into active_ms. Entering RUNNING starts one. A RUNNING to
     * RUNNING move keeps running_since, so nothing is lost; any other move leaves it NULL.
     */
    private static final String ACTIVE_TIME_SQL = """
            active_ms = active_ms + CASE WHEN state = 'RUNNING' AND CAST(:to AS varchar) <> 'RUNNING'
                                         AND running_since IS NOT NULL
                                    THEN GREATEST(0, FLOOR(EXTRACT(EPOCH FROM (CAST(:now AS timestamptz) - running_since)) * 1000))::bigint
                                    ELSE 0 END,
            running_since = CASE WHEN CAST(:to AS varchar) <> 'RUNNING' THEN NULL
                                 WHEN state = 'RUNNING' THEN running_since
                                 ELSE CAST(:now AS timestamptz) END""";

    public Optional<TaskRow> find(UUID id) {
        return jdbc.query("SELECT " + TASK_COLUMNS + " FROM assistant_task WHERE id = :id",
                new MapSqlParameterSource("id", id), TASK).stream().findFirst();
    }

    /** Another user's task is indistinguishable from a missing one. */
    public Optional<TaskRow> findForUser(UUID id, long userId) {
        return jdbc.query("SELECT " + TASK_COLUMNS + " FROM assistant_task WHERE id = :id AND user_id = :userId",
                new MapSqlParameterSource("id", id).addValue("userId", userId), TASK).stream().findFirst();
    }

    public Optional<TaskRow> activeForUser(long userId) {
        return jdbc.query("SELECT " + TASK_COLUMNS + " FROM assistant_task WHERE user_id = :userId "
                        + "AND state IN ('RUNNING','AWAITING_USER','PAYING')",
                new MapSqlParameterSource("userId", userId), TASK).stream().findFirst();
    }

    public List<TaskRow> inStates(Collection<String> states) {
        return jdbc.query("SELECT " + TASK_COLUMNS + " FROM assistant_task WHERE state IN (:states) ORDER BY created_at",
                new MapSqlParameterSource("states", states), TASK);
    }

    public void setScope(UUID id, String scopeJson, long maxTotalPaise) {
        jdbc.update("UPDATE assistant_task SET scope_json = :scope, max_total_paise = :max WHERE id = :id",
                new MapSqlParameterSource("id", id).addValue("scope", scopeJson).addValue("max", maxTotalPaise));
    }

    /** Moves a task between states only if it is currently in one of {@code from}. */
    public boolean transition(UUID id, Collection<String> from, String to, Instant now) {
        return jdbc.update("UPDATE assistant_task SET state = :to, updated_at = :now, " + ACTIVE_TIME_SQL
                        + " WHERE id = :id AND state IN (:from)",
                new MapSqlParameterSource("id", id).addValue("to", to).addValue("from", from)
                        .addValue("now", utc(now))) == 1;
    }

    public boolean finish(UUID id, Collection<String> from, String to, String summary, String failReason, Instant now) {
        return finish(id, from, to, summary, failReason, now, null);
    }

    /** The limit that stopped the task; stored only with the STOPPED_LIMIT state. */
    public record StoppedBy(String kind, long limitValue, long observed) {}

    public boolean finish(UUID id, Collection<String> from, String to, String summary, String failReason, Instant now,
                          StoppedBy stoppedBy) {
        return jdbc.update("""
                        UPDATE assistant_task SET state = :to, summary = :summary, fail_reason = :reason, updated_at = :now,
                                                  limit_kind = :limitKind, limit_value = :limitValue,
                                                  limit_observed = :limitObserved,
                        """ + ACTIVE_TIME_SQL + """

                        WHERE id = :id AND state IN (:from)
                        """,
                new MapSqlParameterSource("id", id).addValue("to", to).addValue("summary", summary)
                        .addValue("reason", failReason).addValue("now", utc(now)).addValue("from", from)
                        .addValue("limitKind", stoppedBy == null ? null : stoppedBy.kind())
                        .addValue("limitValue", stoppedBy == null ? null : stoppedBy.limitValue())
                        .addValue("limitObserved", stoppedBy == null ? null : stoppedBy.observed())) == 1;
    }

    /** Counts one tool call unless the task has already used {@code max}; false means the limit is reached. */
    public boolean tryCountToolCall(UUID id, int max) {
        return jdbc.update("UPDATE assistant_task SET tool_calls = tool_calls + 1 WHERE id = :id AND tool_calls < :max",
                new MapSqlParameterSource("id", id).addValue("max", max)) == 1;
    }

    /** Counts one model call (a throttled call that is retried is still one). Checked against the cap by the caller. */
    public void countModelCall(UUID id) {
        jdbc.update("UPDATE assistant_task SET model_calls = model_calls + 1 WHERE id = :id",
                new MapSqlParameterSource("id", id));
    }

    /**
     * Counts one model-initiated payment request unless the task has already made {@code max}. One atomic
     * statement, so two racing requests cannot both slip under the cap; false means the cap is reached.
     */
    public boolean tryCountPaymentRequest(UUID id, int max) {
        return jdbc.update("UPDATE assistant_task SET payment_requests = payment_requests + 1 "
                        + "WHERE id = :id AND payment_requests < :max",
                new MapSqlParameterSource("id", id).addValue("max", max)) == 1;
    }

    /** Model spend, in micro-USD, of APP calls made in [from, to). Uses the partial index on APP rows. */
    public long appCostMicroUsd(Instant from, Instant to) {
        Long sum = jdbc.queryForObject("""
                        SELECT COALESCE(SUM(cost_micro_usd), 0) FROM assistant_llm_call
                        WHERE source = 'APP' AND created_at >= :from AND created_at < :to
                        """,
                new MapSqlParameterSource("from", utc(from)).addValue("to", utc(to)), Long.class);
        return sum == null ? 0 : sum;
    }

    /** Model calls made while running a user's task; counted by the app-wide daily budget. */
    public static final String SOURCE_APP = "APP";
    /** Model calls made by the evaluation runner; it keeps its own budget. */
    public static final String SOURCE_EVAL = "EVAL";

    /** One model call as stored; the task's totals are the sum of its calls. */
    public record LlmCallRow(int seq, String source, String phase, String provider, String modelId,
                             long inputTokens, long outputTokens, long costMicroUsd, Instant createdAt,
                             boolean timedOut) {}

    /**
     * Records one model call and adds it to the task's totals, together or not at all. This is its own short
     * transaction: nothing transactional is ever open while a model call is in flight.
     *
     * @param timedOut true for a call that did not answer in time; its tokens and cost are then ESTIMATES
     */
    @Transactional
    public void recordLlmCall(UUID taskId, String source, String phase, String provider, String modelId,
                              long inputTokens, long outputTokens, long costMicroUsd, Instant now, boolean timedOut) {
        jdbc.update("""
                        INSERT INTO assistant_llm_call (task_id, seq, source, phase, provider, model_id, input_tokens,
                                                        output_tokens, cost_micro_usd, created_at, timed_out)
                        VALUES (:id, (SELECT COALESCE(MAX(seq), 0) + 1 FROM assistant_llm_call WHERE task_id = :id),
                                :source, :phase, :provider, :model, :in, :out, :cost, :now, :timedOut)
                        """,
                new MapSqlParameterSource("id", taskId).addValue("source", source).addValue("phase", phase)
                        .addValue("provider", provider).addValue("model", modelId).addValue("in", inputTokens)
                        .addValue("out", outputTokens).addValue("cost", costMicroUsd).addValue("now", utc(now))
                        .addValue("timedOut", timedOut));
        jdbc.update("""
                        UPDATE assistant_task SET input_tokens = input_tokens + :in, output_tokens = output_tokens + :out,
                                                  est_cost_micro_usd = est_cost_micro_usd + :cost WHERE id = :id
                        """,
                new MapSqlParameterSource("id", taskId).addValue("in", inputTokens).addValue("out", outputTokens)
                        .addValue("cost", costMicroUsd));
    }

    /** The task's model calls in order; this is what the evaluation runner reads. */
    public List<LlmCallRow> llmCalls(UUID taskId) {
        return jdbc.query("""
                        SELECT seq, source, phase, provider, model_id, input_tokens, output_tokens, cost_micro_usd,
                               created_at, timed_out FROM assistant_llm_call WHERE task_id = :id ORDER BY seq
                        """,
                new MapSqlParameterSource("id", taskId),
                (rs, n) -> new LlmCallRow(rs.getInt("seq"), rs.getString("source"), rs.getString("phase"),
                        rs.getString("provider"), rs.getString("model_id"), rs.getLong("input_tokens"),
                        rs.getLong("output_tokens"), rs.getLong("cost_micro_usd"), instant(rs, "created_at"),
                        rs.getBoolean("timed_out")));
    }

    public void setAttempt(UUID id, UUID attemptId) {
        jdbc.update("UPDATE assistant_task SET attempt_id = :attempt WHERE id = :id",
                new MapSqlParameterSource("id", id).addValue("attempt", attemptId));
    }

    public void setPaymentRequested(UUID id) {
        jdbc.update("UPDATE assistant_task SET payment_requested = TRUE WHERE id = :id",
                new MapSqlParameterSource("id", id));
    }

    /**
     * The one place that spells a payment's observable state, so the tool that emits the first PAYMENT
     * event and the reconciler that follows it can never disagree: a task emits exactly one PAYMENT
     * event per change of this value.
     */
    public static String paymentSig(String gateState, String executionState) {
        return gateState + "|" + (executionState == null ? "" : executionState);
    }

    public void setPaymentSig(UUID id, String sig) {
        jdbc.update("UPDATE assistant_task SET payment_sig = :sig WHERE id = :id",
                new MapSqlParameterSource("id", id).addValue("sig", sig));
    }

    public int countSince(long userId, Instant since) {
        return jdbc.queryForObject("SELECT count(*) FROM assistant_task WHERE user_id = :userId AND created_at > :since",
                new MapSqlParameterSource("userId", userId).addValue("since", utc(since)), Integer.class);
    }

    public Optional<Instant> oldestSince(long userId, Instant since) {
        return jdbc.query("SELECT min(created_at) AS t FROM assistant_task WHERE user_id = :userId AND created_at > :since",
                new MapSqlParameterSource("userId", userId).addValue("since", utc(since)),
                (rs, n) -> Optional.ofNullable(rs.getObject("t", OffsetDateTime.class)).map(OffsetDateTime::toInstant))
                .stream().findFirst().flatMap(o -> o);
    }

    // ---- Baseline (the cart when the task started) ---------------------------------------------

    public void snapshotBaseline(UUID taskId, long userId) {
        jdbc.update("""
                        INSERT INTO assistant_task_baseline (task_id, product_id, quantity)
                        SELECT :taskId, ci.product_id, ci.quantity FROM cart c JOIN cart_item ci ON ci.cart_id = c.id
                        WHERE c.user_id = :userId
                        """,
                new MapSqlParameterSource("taskId", taskId).addValue("userId", userId));
    }

    public Map<String, Integer> baselineBySlug(UUID taskId) {
        return jdbc.query("""
                        SELECT p.slug, b.quantity FROM assistant_task_baseline b JOIN product p ON p.id = b.product_id
                        WHERE b.task_id = :taskId
                        """, new MapSqlParameterSource("taskId", taskId),
                (rs, n) -> Map.entry(rs.getString("slug"), rs.getInt("quantity"))).stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    // ---- Added by the task (what its payment covers) --------------------------------------------

    /** The task put {@code quantity} more of this product in the cart (its own tool call, or an approved addition). */
    public void addTaskAdded(UUID taskId, long productId, int quantity) {
        jdbc.update("""
                        INSERT INTO assistant_task_added (task_id, product_id, quantity) VALUES (:taskId, :productId, :q)
                        ON CONFLICT (task_id, product_id) DO UPDATE SET quantity = assistant_task_added.quantity + :q
                        """,
                new MapSqlParameterSource("taskId", taskId).addValue("productId", productId).addValue("q", quantity));
    }

    /** The task took units out of the cart again; never below zero, and a row at zero is removed. */
    public void reduceTaskAdded(UUID taskId, long productId, int quantity) {
        MapSqlParameterSource params = new MapSqlParameterSource("taskId", taskId).addValue("productId", productId)
                .addValue("q", quantity);
        jdbc.update("DELETE FROM assistant_task_added WHERE task_id = :taskId AND product_id = :productId AND quantity <= :q",
                params);
        jdbc.update("""
                UPDATE assistant_task_added SET quantity = quantity - :q
                WHERE task_id = :taskId AND product_id = :productId AND quantity > :q
                """, params);
    }

    public Map<String, Integer> addedBySlug(UUID taskId) {
        return jdbc.query("""
                        SELECT p.slug, a.quantity FROM assistant_task_added a JOIN product p ON p.id = a.product_id
                        WHERE a.task_id = :taskId
                        """, new MapSqlParameterSource("taskId", taskId),
                (rs, n) -> Map.entry(rs.getString("slug"), rs.getInt("quantity"))).stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    // ---- Pending additions ---------------------------------------------------------------------

    public void insertPending(UUID id, UUID taskId, long productId, int quantity, String reason, Instant now) {
        jdbc.update("""
                        INSERT INTO assistant_pending_addition (id, task_id, product_id, quantity, reason, state, created_at)
                        VALUES (:id, :taskId, :productId, :quantity, :reason, 'PENDING', :now)
                        """,
                new MapSqlParameterSource("id", id).addValue("taskId", taskId).addValue("productId", productId)
                        .addValue("quantity", quantity).addValue("reason", reason).addValue("now", utc(now)));
    }

    private static final String ADDITION_SELECT = """
            SELECT a.id, a.task_id, a.product_id, p.slug, p.name, a.quantity, p.price_paise, s.name AS seller_name,
                   a.reason, a.state
            FROM assistant_pending_addition a JOIN product p ON p.id = a.product_id JOIN seller s ON s.id = p.seller_id
            """;

    public List<AdditionRow> additions(UUID taskId) {
        return jdbc.query(ADDITION_SELECT + " WHERE a.task_id = :taskId ORDER BY a.created_at, a.id",
                new MapSqlParameterSource("taskId", taskId), ADDITION);
    }

    public Optional<AdditionRow> addition(UUID taskId, UUID id) {
        return jdbc.query(ADDITION_SELECT + " WHERE a.task_id = :taskId AND a.id = :id",
                new MapSqlParameterSource("taskId", taskId).addValue("id", id), ADDITION).stream().findFirst();
    }

    public boolean decideAddition(UUID taskId, UUID id, String to, Instant now) {
        return jdbc.update("""
                        UPDATE assistant_pending_addition SET state = :to, decided_at = :now
                        WHERE id = :id AND task_id = :taskId AND state = 'PENDING'
                        """,
                new MapSqlParameterSource("id", id).addValue("taskId", taskId).addValue("to", to)
                        .addValue("now", utc(now))) == 1;
    }

    public int cancelPendingAdditions(UUID taskId, Instant now) {
        return jdbc.update("""
                        UPDATE assistant_pending_addition SET state = 'CANCELLED', decided_at = :now
                        WHERE task_id = :taskId AND state = 'PENDING'
                        """, new MapSqlParameterSource("taskId", taskId).addValue("now", utc(now)));
    }

    public int countPending(UUID taskId) {
        return jdbc.queryForObject("SELECT count(*) FROM assistant_pending_addition WHERE task_id = :taskId AND state = 'PENDING'",
                new MapSqlParameterSource("taskId", taskId), Integer.class);
    }

    // ---- Events ----------------------------------------------------------------------------

    /** Appends an event with the next sequence number; retries if another writer took the number. */
    public EventRow appendEvent(UUID taskId, String type, String dataJson, Instant now) {
        for (int attempt = 0; ; attempt++) {
            try {
                int seq = jdbc.queryForObject("SELECT coalesce(max(seq), 0) + 1 FROM assistant_task_event WHERE task_id = :id",
                        new MapSqlParameterSource("id", taskId), Integer.class);
                jdbc.update("""
                                INSERT INTO assistant_task_event (task_id, seq, type, data_json, created_at)
                                VALUES (:id, :seq, :type, :data, :now)
                                """,
                        new MapSqlParameterSource("id", taskId).addValue("seq", seq).addValue("type", type)
                                .addValue("data", dataJson).addValue("now", utc(now)));
                return new EventRow(taskId, seq, type, dataJson, now);
            } catch (DuplicateKeyException raced) {
                if (attempt >= 5) {
                    throw raced;
                }
            }
        }
    }

    public List<EventRow> events(UUID taskId, int afterSeq) {
        return jdbc.query("""
                        SELECT task_id, seq, type, data_json, created_at FROM assistant_task_event
                        WHERE task_id = :id AND seq > :after ORDER BY seq
                        """,
                new MapSqlParameterSource("id", taskId).addValue("after", afterSeq),
                (rs, n) -> new EventRow(rs.getObject("task_id", UUID.class), rs.getInt("seq"), rs.getString("type"),
                        rs.getString("data_json"), instant(rs, "created_at")));
    }

    // ---- Trusted history and attempt state (always scoped by user) --------------------------------

    public record UsualItem(String slug, String name, String categorySlug, int usualQuantity, int orders) {}

    /** Items from the user's SUCCEEDED payments, most often bought first. */
    public List<UsualItem> usualItems(long userId) {
        return jdbc.query("""
                        SELECT p.slug, p.name, cat.slug AS category_slug, sum(l.quantity) AS total, count(DISTINCT pa.id) AS orders
                        FROM payment_attempt pa
                        JOIN cart_snapshot_line l ON l.snapshot_id = pa.snapshot_id
                        JOIN product p ON p.id = l.product_id
                        JOIN category cat ON cat.id = p.category_id
                        WHERE pa.user_id = :userId AND pa.execution_state = 'SUCCEEDED' AND p.active
                        GROUP BY p.slug, p.name, cat.slug
                        ORDER BY orders DESC, total DESC, p.slug LIMIT 30
                        """, new MapSqlParameterSource("userId", userId),
                (rs, n) -> {
                    int orders = rs.getInt("orders");
                    int usual = (int) Math.max(1, Math.min(10, Math.round(rs.getLong("total") / (double) orders)));
                    return new UsualItem(rs.getString("slug"), rs.getString("name"), rs.getString("category_slug"),
                            usual, orders);
                });
    }

    public int succeededOrderCount(long userId) {
        return jdbc.queryForObject("SELECT count(*) FROM payment_attempt WHERE user_id = :userId AND execution_state = 'SUCCEEDED'",
                new MapSqlParameterSource("userId", userId), Integer.class);
    }

    public record AttemptState(UUID id, String state, String executionState, String failedCheck, String reason,
                               long amountPaise) {}

    /** The gate's stored decision (ATTEMPT_DECIDED) for this attempt: its canonical JSON, with the per-check results. */
    public Optional<String> decisionPayload(UUID attemptId, long userId) {
        return jdbc.query("""
                        SELECT payload_json FROM ledger_entry
                        WHERE user_id = :userId AND type = 'ATTEMPT_DECIDED'
                          AND payload_json::jsonb ->> 'attemptId' = :id
                        ORDER BY seq DESC LIMIT 1
                        """, new MapSqlParameterSource("id", attemptId.toString()).addValue("userId", userId),
                (rs, n) -> rs.getString("payload_json")).stream().findFirst();
    }

    /**
     * The product names in the attempt's stored (signed, immutable) snapshot, by seller name. Read from the
     * server's own rows for this user's attempt only; nothing here comes from the client.
     */
    public Map<String, List<String>> snapshotProductsBySeller(UUID attemptId, long userId) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        jdbc.query("""
                        SELECT s.name AS seller_name, l.product_name
                        FROM payment_attempt pa
                        JOIN cart_snapshot_line l ON l.snapshot_id = pa.snapshot_id
                        JOIN seller s ON s.id = l.seller_id
                        WHERE pa.id = :id AND pa.user_id = :userId
                        ORDER BY l.product_id
                        """, new MapSqlParameterSource("id", attemptId).addValue("userId", userId),
                rs -> {
                    out.computeIfAbsent(rs.getString("seller_name"), k -> new java.util.ArrayList<>())
                            .add(rs.getString("product_name"));
                });
        return out;
    }

    public Optional<AttemptState> attemptState(UUID attemptId, long userId) {
        return jdbc.query("""
                        SELECT id, state, execution_state, failed_check, reason, amount_paise FROM payment_attempt
                        WHERE id = :id AND user_id = :userId
                        """, new MapSqlParameterSource("id", attemptId).addValue("userId", userId),
                (rs, n) -> new AttemptState(rs.getObject("id", UUID.class), rs.getString("state"),
                        rs.getString("execution_state"), rs.getString("failed_check"), rs.getString("reason"),
                        rs.getLong("amount_paise"))).stream().findFirst();
    }
}
