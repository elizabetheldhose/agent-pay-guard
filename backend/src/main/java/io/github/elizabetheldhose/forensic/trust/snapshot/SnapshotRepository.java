package io.github.elizabetheldhose.forensic.trust.snapshot;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Cart snapshots. Rows are insert-only; a trigger rejects UPDATE and DELETE. */
@Repository
public class SnapshotRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public SnapshotRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A line of the user's live cart with the catalog state needed to freeze it. */
    public record CartLine(long productId, String slug, String name, long sellerId, String categorySlug,
                           int quantity, int pricePaise, Integer mrpPaise, boolean active, int stockQty) {}

    public record SnapshotRow(UUID id, long userId, UUID agentId, String currency, long itemTotalPaise,
                              long deliveryFeePaise, long handlingFeePaise, long totalPaise, byte[] snapshotHash,
                              Instant createdAt) {}

    public record LineRow(long productId, String productSlug, String productName, long sellerId,
                          String categorySlug, int quantity, int unitPricePaise) {}

    /** Current catalog state of a product, for the gate's price and availability checks. */
    public record ProductState(long productId, int pricePaise, Integer mrpPaise, boolean active, int stockQty) {}

    private static final RowMapper<SnapshotRow> SNAPSHOT = (rs, n) -> new SnapshotRow(
            rs.getObject("id", UUID.class), rs.getLong("user_id"), rs.getObject("agent_id", UUID.class),
            rs.getString("currency"), rs.getLong("item_total_paise"), rs.getLong("delivery_fee_paise"),
            rs.getLong("handling_fee_paise"), rs.getLong("total_paise"), rs.getBytes("snapshot_hash"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private static final RowMapper<LineRow> LINE = (rs, n) -> new LineRow(rs.getLong("product_id"),
            rs.getString("product_slug"), rs.getString("product_name"), rs.getLong("seller_id"),
            rs.getString("category_slug"), rs.getInt("quantity"), rs.getInt("unit_price_paise"));

    private static final String SNAPSHOT_COLUMNS = """
            id, user_id, agent_id, currency, item_total_paise, delivery_fee_paise, handling_fee_paise,
            total_paise, snapshot_hash, created_at""";

    /** The user's cart lines in one statement (one consistent read), ordered by product id. */
    public List<CartLine> userCartLines(long userId) {
        return jdbc.query("""
                        SELECT p.id, p.slug, p.name, p.seller_id, cat.slug AS category_slug, ci.quantity,
                               p.price_paise, p.mrp_paise, p.active, p.stock_qty
                        FROM cart c
                        JOIN cart_item ci ON ci.cart_id = c.id
                        JOIN product p ON p.id = ci.product_id
                        JOIN category cat ON cat.id = p.category_id
                        WHERE c.user_id = :userId
                        ORDER BY p.id
                        """,
                new MapSqlParameterSource("userId", userId),
                (rs, n) -> new CartLine(rs.getLong("id"), rs.getString("slug"), rs.getString("name"),
                        rs.getLong("seller_id"), rs.getString("category_slug"), rs.getInt("quantity"),
                        rs.getInt("price_paise"), (Integer) rs.getObject("mrp_paise"), rs.getBoolean("active"),
                        rs.getInt("stock_qty")));
    }

    public void insert(SnapshotRow s, List<LineRow> lines) {
        jdbc.update("""
                        INSERT INTO cart_snapshot (id, user_id, agent_id, currency, item_total_paise,
                                                   delivery_fee_paise, handling_fee_paise, total_paise,
                                                   snapshot_hash, created_at)
                        VALUES (:id, :userId, :agentId, :currency, :items, :delivery, :handling, :total, :hash, :createdAt)
                        """,
                new MapSqlParameterSource("id", s.id()).addValue("userId", s.userId())
                        .addValue("agentId", s.agentId()).addValue("currency", s.currency())
                        .addValue("items", s.itemTotalPaise()).addValue("delivery", s.deliveryFeePaise())
                        .addValue("handling", s.handlingFeePaise()).addValue("total", s.totalPaise())
                        .addValue("hash", s.snapshotHash())
                        .addValue("createdAt", s.createdAt().atOffset(ZoneOffset.UTC)));
        for (LineRow line : lines) {
            jdbc.update("""
                            INSERT INTO cart_snapshot_line (snapshot_id, product_id, product_slug, product_name,
                                                            seller_id, category_slug, quantity, unit_price_paise)
                            VALUES (:snapshotId, :productId, :slug, :name, :sellerId, :category, :quantity, :price)
                            """,
                    new MapSqlParameterSource("snapshotId", s.id()).addValue("productId", line.productId())
                            .addValue("slug", line.productSlug()).addValue("name", line.productName())
                            .addValue("sellerId", line.sellerId()).addValue("category", line.categorySlug())
                            .addValue("quantity", line.quantity()).addValue("price", line.unitPricePaise()));
        }
    }

    public Optional<SnapshotRow> find(UUID id) {
        return jdbc.query("SELECT " + SNAPSHOT_COLUMNS + " FROM cart_snapshot WHERE id = :id",
                new MapSqlParameterSource("id", id), SNAPSHOT).stream().findFirst();
    }

    /** Locks the snapshot row until commit: attempts that use one snapshot run one at a time. */
    public Optional<SnapshotRow> lock(UUID id) {
        return jdbc.query("SELECT " + SNAPSHOT_COLUMNS + " FROM cart_snapshot WHERE id = :id FOR UPDATE",
                new MapSqlParameterSource("id", id), SNAPSHOT).stream().findFirst();
    }

    public List<LineRow> lines(UUID snapshotId) {
        return jdbc.query("""
                        SELECT product_id, product_slug, product_name, seller_id, category_slug, quantity,
                               unit_price_paise
                        FROM cart_snapshot_line WHERE snapshot_id = :id ORDER BY product_id
                        """, new MapSqlParameterSource("id", snapshotId), LINE);
    }

    public Map<Long, ProductState> productStates(Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.query("SELECT id, price_paise, mrp_paise, active, stock_qty FROM product WHERE id IN (:ids)",
                        new MapSqlParameterSource("ids", productIds),
                        (rs, n) -> new ProductState(rs.getLong("id"), rs.getInt("price_paise"),
                                (Integer) rs.getObject("mrp_paise"), rs.getBoolean("active"), rs.getInt("stock_qty")))
                .stream().collect(Collectors.toMap(ProductState::productId, Function.identity()));
    }

    /** Ids among {@code sellerIds} whose seller row is NOT verified right now (current DB state, never cached). */
    public java.util.Set<Long> unverifiedSellerIds(Collection<Long> sellerIds) {
        if (sellerIds.isEmpty()) {
            return java.util.Set.of();
        }
        return new java.util.HashSet<>(jdbc.queryForList("SELECT id FROM seller WHERE id IN (:ids) AND NOT verified",
                new MapSqlParameterSource("ids", sellerIds), Long.class));
    }

    /** Display names of the given sellers, sorted, for the NEEDS_USER reasons stored in the ledger. */
    public List<String> sellerNames(Collection<Long> sellerIds) {
        if (sellerIds.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("SELECT name FROM seller WHERE id IN (:ids) ORDER BY name",
                new MapSqlParameterSource("ids", sellerIds), String.class);
    }

    /** True if another attempt (other than {@code exceptAttempt}) already APPROVED this snapshot. */
    public boolean usedByApprovedAttempt(UUID snapshotId, UUID exceptAttempt) {
        Boolean used = jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM payment_attempt
                                       WHERE snapshot_id = :id AND state = 'APPROVED' AND id <> :except)
                        """,
                new MapSqlParameterSource("id", snapshotId).addValue("except", exceptAttempt), Boolean.class);
        return Boolean.TRUE.equals(used);
    }
}
