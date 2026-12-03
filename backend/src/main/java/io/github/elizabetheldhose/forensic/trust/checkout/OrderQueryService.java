package io.github.elizabetheldhose.forensic.trust.checkout;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.OrderDetail;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.OrderLedgerEntry;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.OrderLine;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.OrderPage;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.OrderSummary;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Paid orders of the signed-in user. There is no orders table: an order is an APPROVED payment that SUCCEEDED, read
 * through its frozen cart snapshot, whoever paid (the user, or an agent such as Limely Assistant). Every query is
 * scoped to the user id, so another user's order is simply not found.
 */
@Service
public class OrderQueryService {
    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 50;
    private static final Pattern CURSOR = Pattern.compile("^(\\d{1,19})\\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$");

    /** Which orders to list: all of them, only the ones an agent paid, or only the user's own. */
    public enum Filter {
        ALL, AGENTS, ME;

        public static Filter parse(String text) {
            if (text == null || text.isBlank()) {
                return ALL;
            }
            return switch (text.toLowerCase(java.util.Locale.ROOT)) {
                case "all" -> ALL;
                case "agents" -> AGENTS;
                case "me" -> ME;
                default -> throw TrustProblem.badRequest("payer must be all, agents or me.");
            };
        }
    }

    private static final String ORDER_COLUMNS = """
            SELECT pa.id, pa.payer, pa.amount_paise, pa.created_at, pa.executed_at, a.name AS agent_name,
                   COALESCE(a.managed, FALSE) AS managed,
                   (SELECT COALESCE(SUM(l.quantity), 0) FROM cart_snapshot_line l WHERE l.snapshot_id = pa.snapshot_id) AS items
            FROM payment_attempt pa
            JOIN cart_snapshot cs ON cs.id = pa.snapshot_id AND cs.user_id = pa.user_id
            LEFT JOIN agent_key a ON a.agent_id = pa.agent_id
            WHERE pa.user_id = :userId AND pa.state = 'APPROVED' AND pa.execution_state = 'SUCCEEDED'
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public OrderQueryService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static String label(String payer, boolean managed, String agentName) {
        if ("USER".equals(payer)) {
            return "You";
        }
        return managed || agentName == null ? "Limely Assistant" : agentName;
    }

    static String cursor(Instant createdAt, UUID id) {
        long micros = createdAt.getEpochSecond() * 1_000_000L + createdAt.getNano() / 1_000L;
        return micros + "." + id;
    }

    /** Newest first, {@code limit} per page; pass the previous page's {@code nextBefore} as {@code before}. */
    @Transactional(readOnly = true)
    public OrderPage list(long userId, Filter filter, String before, Integer requestedLimit) {
        int limit = requestedLimit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(requestedLimit, MAX_LIMIT));
        MapSqlParameterSource params = new MapSqlParameterSource("userId", userId).addValue("limit", limit + 1);
        StringBuilder sql = new StringBuilder(ORDER_COLUMNS);
        switch (filter) {
            case AGENTS -> sql.append(" AND pa.payer = 'AGENT'\n");
            case ME -> sql.append(" AND pa.payer = 'USER'\n");
            default -> { }
        }
        if (before != null && !before.isBlank()) {
            Matcher m = CURSOR.matcher(before);
            if (!m.matches()) {
                throw TrustProblem.badRequest("before is not a valid cursor.");
            }
            long micros = Long.parseLong(m.group(1));
            Instant at = Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L);
            sql.append(" AND (pa.created_at, pa.id) < (:beforeAt, :beforeId)\n");
            params.addValue("beforeAt", at.atOffset(ZoneOffset.UTC)).addValue("beforeId", UUID.fromString(m.group(2)));
        }
        sql.append(" ORDER BY pa.created_at DESC, pa.id DESC LIMIT :limit");
        List<Row> rows = jdbc.query(sql.toString(), params, (rs, n) -> new Row(rs.getObject("id", UUID.class),
                rs.getString("payer"), rs.getLong("amount_paise"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                Optional.ofNullable(rs.getObject("executed_at", OffsetDateTime.class)).map(OffsetDateTime::toInstant)
                        .orElse(null),
                rs.getString("agent_name"), rs.getBoolean("managed"), rs.getInt("items")));
        boolean more = rows.size() > limit;
        List<Row> page = more ? rows.subList(0, limit) : rows;
        List<OrderSummary> orders = page.stream().map(r -> new OrderSummary(r.id(), r.payer(),
                label(r.payer(), r.managed(), r.agentName()), r.amountPaise(), r.items(),
                r.executedAt() != null ? r.executedAt() : r.createdAt())).toList();
        String next = more ? cursor(page.getLast().createdAt(), page.getLast().id()) : null;
        return new OrderPage(orders, next);
    }

    /** One paid order of this user; anything else (unpaid, someone else's, unknown) is not found. */
    @Transactional(readOnly = true)
    public OrderDetail detail(long userId, UUID id) {
        MapSqlParameterSource params = new MapSqlParameterSource("userId", userId).addValue("id", id);
        Row row = jdbc.query(ORDER_COLUMNS + " AND pa.id = :id", params, (rs, n) -> new Row(rs.getObject("id", UUID.class),
                rs.getString("payer"), rs.getLong("amount_paise"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                Optional.ofNullable(rs.getObject("executed_at", OffsetDateTime.class)).map(OffsetDateTime::toInstant)
                        .orElse(null),
                rs.getString("agent_name"), rs.getBoolean("managed"), rs.getInt("items")))
                .stream().findFirst().orElseThrow(() -> TrustProblem.notFound("Order"));
        long[] fees = jdbc.queryForObject("""
                        SELECT cs.item_total_paise, cs.delivery_fee_paise, cs.handling_fee_paise
                        FROM payment_attempt pa JOIN cart_snapshot cs ON cs.id = pa.snapshot_id
                        WHERE pa.id = :id AND pa.user_id = :userId
                        """, params, (rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)});
        List<OrderLine> lines = jdbc.query("""
                        SELECT l.product_slug, l.product_name, l.quantity, l.unit_price_paise
                        FROM payment_attempt pa JOIN cart_snapshot_line l ON l.snapshot_id = pa.snapshot_id
                        WHERE pa.id = :id AND pa.user_id = :userId ORDER BY l.product_id
                        """, params, (rs, n) -> new OrderLine(rs.getString("product_slug"), rs.getString("product_name"),
                rs.getInt("quantity"), rs.getLong("unit_price_paise"),
                (long) rs.getInt("quantity") * rs.getLong("unit_price_paise")));
        List<OrderLedgerEntry> ledger = jdbc.query("""
                        SELECT seq, type, created_at, hash FROM ledger_entry
                        WHERE user_id = :userId AND payload_json::jsonb ->> 'attemptId' = :attemptId
                        ORDER BY seq
                        """, new MapSqlParameterSource("userId", userId).addValue("attemptId", id.toString()),
                (rs, n) -> new OrderLedgerEntry(rs.getLong("seq"), rs.getString("type"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(), Hashing.hex(rs.getBytes("hash"))));
        return new OrderDetail(row.id(), row.payer(), label(row.payer(), row.managed(), row.agentName()), "PAID",
                row.createdAt(), row.executedAt() != null ? row.executedAt() : row.createdAt(), lines, fees[0], fees[1],
                fees[2], row.amountPaise(), ledger);
    }

    private record Row(UUID id, String payer, long amountPaise, Instant createdAt, Instant executedAt,
                       String agentName, boolean managed, int items) {}
}
