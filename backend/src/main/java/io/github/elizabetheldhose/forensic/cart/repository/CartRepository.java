package io.github.elizabetheldhose.forensic.cart.repository;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * Cart persistence in plain SQL so that each statement's locking is explicit.
 *
 * <p><strong>Lock order.</strong> Every write path locks rows in the same order:
 * {@code shopper_session} (touch) → {@code cart} (version bump) → {@code cart_item}. The cart
 * row lock is taken by {@link #lockForIncrement} or {@link #bumpVersionIfMatches}, and only
 * after that does any statement touch {@code cart_item}. Concurrent writes to one cart therefore
 * queue on the cart row instead of deadlocking.</p>
 *
 * <p><strong>Sign-in merge.</strong> The merge extends the same order:
 * {@code shopper_session} (guest, {@code FOR UPDATE}) → {@code app_user} → user {@code cart} →
 * guest {@code cart} → {@code cart_item}. The user cart row is always locked before the guest cart
 * row, and no other path locks two carts.</p>
 *
 * <p><strong>Ownership.</strong> A cart has exactly one owner: a guest session
 * ({@code session_id}) or a user ({@code user_id}); see V3.</p>
 */
@Repository
public class CartRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public CartRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ProductRow(long id, String slug, boolean active, int stockQty) {}

    public record CartRef(long id, long version) {}

    public record LineRow(String slug, String name, String unitLabel, String imageUrl, int pricePaise,
                          Integer mrpPaise, int stockQty, boolean active, int quantity,
                          int priceAtAddPaise) {}

    private static final RowMapper<LineRow> LINE_MAPPER = (rs, rowNum) -> new LineRow(
            rs.getString("slug"), rs.getString("name"), rs.getString("unit_label"),
            rs.getString("image_url"), rs.getInt("price_paise"),
            (Integer) rs.getObject("mrp_paise"), rs.getInt("stock_qty"), rs.getBoolean("active"),
            rs.getInt("quantity"), rs.getInt("price_at_add_paise"));

    public Optional<ProductRow> findProduct(String slug) {
        return jdbc.query("SELECT id, slug, active, stock_qty FROM product WHERE slug = :slug",
                new MapSqlParameterSource("slug", slug),
                (rs, rowNum) -> new ProductRow(rs.getLong("id"), rs.getString("slug"),
                        rs.getBoolean("active"), rs.getInt("stock_qty")))
                .stream().findFirst();
    }

    /** A cart line as the merge sees it. */
    public record MergeLine(long productId, int quantity, int priceAtAddPaise, OffsetDateTime addedAt,
                            boolean active, int stockQty) {}

    private static final RowMapper<CartRef> REF_MAPPER =
            (rs, rowNum) -> new CartRef(rs.getLong("id"), rs.getLong("version"));

    public Optional<CartRef> findByUser(long userId) {
        return jdbc.query("SELECT id, version FROM cart WHERE user_id = :userId",
                new MapSqlParameterSource("userId", userId), REF_MAPPER).stream().findFirst();
    }

    /** Locks the user's cart row until commit, if it exists. */
    public Optional<CartRef> lockByUser(long userId) {
        return jdbc.query("SELECT id, version FROM cart WHERE user_id = :userId FOR UPDATE",
                new MapSqlParameterSource("userId", userId), REF_MAPPER).stream().findFirst();
    }

    /** Locks the guest session's cart row until commit, if it exists. */
    public Optional<CartRef> lockBySession(long sessionId) {
        return jdbc.query("SELECT id, version FROM cart WHERE session_id = :sessionId FOR UPDATE",
                new MapSqlParameterSource("sessionId", sessionId), REF_MAPPER).stream().findFirst();
    }

    public Optional<CartRef> findBySession(long sessionId) {
        return jdbc.query("SELECT id, version FROM cart WHERE session_id = :sessionId",
                new MapSqlParameterSource("sessionId", sessionId),
                (rs, rowNum) -> new CartRef(rs.getLong("id"), rs.getLong("version")))
                .stream().findFirst();
    }

    /**
     * Creates the cart if needed and bumps its version, in one statement that leaves the cart row
     * locked until commit. A new cart starts at version 1 because this write is its first change.
     */
    public CartRef lockForIncrement(long sessionId, Instant now) {
        return jdbc.queryForObject("""
                        INSERT INTO cart (session_id, version, created_at, updated_at)
                        VALUES (:sessionId, 1, :now, :now)
                        ON CONFLICT (session_id) DO UPDATE
                            SET version = cart.version + 1, updated_at = EXCLUDED.updated_at
                        RETURNING id, version
                        """,
                new MapSqlParameterSource("sessionId", sessionId).addValue("now", utc(now)),
                (rs, rowNum) -> new CartRef(rs.getLong("id"), rs.getLong("version")));
    }

    /** {@link #lockForIncrement} for a signed-in user's cart. */
    public CartRef lockForIncrementByUser(long userId, Instant now) {
        return jdbc.queryForObject("""
                        INSERT INTO cart (user_id, version, created_at, updated_at)
                        VALUES (:userId, 1, :now, :now)
                        ON CONFLICT (user_id) WHERE user_id IS NOT NULL DO UPDATE
                            SET version = cart.version + 1, updated_at = EXCLUDED.updated_at
                        RETURNING id, version
                        """,
                new MapSqlParameterSource("userId", userId).addValue("now", utc(now)), REF_MAPPER);
    }

    /**
     * Moves a guest cart to a user as-is (sign-in when the user has no cart yet). The caller holds
     * the lock on the guest cart row.
     */
    public long reassignToUser(long cartId, long userId, Instant now) {
        Long version = jdbc.queryForObject("""
                        UPDATE cart SET user_id = :userId, session_id = NULL,
                                        version = version + 1, updated_at = :now
                        WHERE id = :cartId
                        RETURNING version
                        """,
                new MapSqlParameterSource("cartId", cartId).addValue("userId", userId)
                        .addValue("now", utc(now)), Long.class);
        if (version == null) {
            throw new IllegalStateException("Reassigned cart vanished while locked.");
        }
        return version;
    }

    /** Lines with product state, for the merge. Call only while holding the cart row lock. */
    public List<MergeLine> findMergeLines(long cartId) {
        return jdbc.query("""
                        SELECT ci.product_id, ci.quantity, ci.price_at_add_paise, ci.added_at,
                               p.active, p.stock_qty
                        FROM cart_item ci JOIN product p ON p.id = ci.product_id
                        WHERE ci.cart_id = :cartId
                        ORDER BY ci.product_id
                        """,
                new MapSqlParameterSource("cartId", cartId),
                (rs, rowNum) -> new MergeLine(rs.getLong("product_id"), rs.getInt("quantity"),
                        rs.getInt("price_at_add_paise"), rs.getObject("added_at", OffsetDateTime.class),
                        rs.getBoolean("active"), rs.getInt("stock_qty")));
    }

    /** Inserts a merged line, keeping the guest line's price_at_add and added_at. */
    public void insertLine(long cartId, long productId, int quantity, int priceAtAddPaise, OffsetDateTime addedAt) {
        jdbc.update("""
                        INSERT INTO cart_item (cart_id, product_id, quantity, price_at_add_paise, added_at)
                        VALUES (:cartId, :productId, :quantity, :price, :addedAt)
                        """,
                new MapSqlParameterSource("cartId", cartId).addValue("productId", productId)
                        .addValue("quantity", quantity).addValue("price", priceAtAddPaise)
                        .addValue("addedAt", addedAt));
    }

    /** Unconditional version bump; the caller already holds the cart row lock. */
    public long bumpVersion(long cartId, Instant now) {
        Long version = jdbc.queryForObject("""
                        UPDATE cart SET version = version + 1, updated_at = :now
                        WHERE id = :cartId RETURNING version
                        """,
                new MapSqlParameterSource("cartId", cartId).addValue("now", utc(now)), Long.class);
        if (version == null) {
            throw new IllegalStateException("Cart vanished while locked.");
        }
        return version;
    }

    public void deleteCart(long cartId) {
        jdbc.update("DELETE FROM cart WHERE id = :cartId", new MapSqlParameterSource("cartId", cartId));
    }

    /**
     * Optimistic-lock check and version bump. Locks the cart row when it matches.
     *
     * @return true if the version matched and was bumped
     */
    public boolean bumpVersionIfMatches(long cartId, long expectedVersion, Instant now) {
        return jdbc.update("""
                        UPDATE cart SET version = version + 1, updated_at = :now
                        WHERE id = :cartId AND version = :expected
                        """,
                new MapSqlParameterSource("cartId", cartId)
                        .addValue("expected", expectedVersion)
                        .addValue("now", utc(now))) == 1;
    }

    public long currentVersion(long cartId) {
        Long version = jdbc.queryForObject("SELECT version FROM cart WHERE id = :cartId",
                new MapSqlParameterSource("cartId", cartId), Long.class);
        return version == null ? 0 : version;
    }

    /**
     * Atomic add/increment in a single statement; never read-modify-write.
     *
     * <ul>
     *   <li>New line: quantity = min(requested, stock, cap), price_at_add = current price.</li>
     *   <li>Existing line: quantity = min(existing + requested, max(existing, min(stock, cap))).
     *       It never exceeds the cap and never drops below what is already in the cart.</li>
     *   <li>The product must be active with stock &gt; 0 at statement time; otherwise no row is
     *       written, so a stock race can't hit the {@code quantity > 0} CHECK.</li>
     * </ul>
     *
     * @return the line's new quantity, or empty when the product is inactive or out of stock
     */
    public Optional<Integer> upsertIncrement(long cartId, long productId, int quantity, int cap, Instant now) {
        return jdbc.queryForList("""
                        INSERT INTO cart_item (cart_id, product_id, quantity, price_at_add_paise, added_at)
                        SELECT :cartId, p.id, LEAST(:quantity, p.stock_qty, :cap), p.price_paise, :now
                        FROM product p
                        WHERE p.id = :productId AND p.active AND p.stock_qty > 0
                        ON CONFLICT (cart_id, product_id) DO UPDATE
                            SET quantity = LEAST(
                                cart_item.quantity + :quantity,
                                GREATEST(cart_item.quantity,
                                         (SELECT LEAST(p2.stock_qty, :cap) FROM product p2 WHERE p2.id = :productId)))
                        RETURNING quantity
                        """,
                new MapSqlParameterSource("cartId", cartId)
                        .addValue("productId", productId)
                        .addValue("quantity", quantity)
                        .addValue("cap", cap)
                        .addValue("now", utc(now)),
                Integer.class).stream().findFirst();
    }

    /** @return true if the line existed and was updated */
    public boolean setQuantity(long cartId, long productId, int quantity) {
        return jdbc.update("""
                        UPDATE cart_item SET quantity = :quantity
                        WHERE cart_id = :cartId AND product_id = :productId
                        """,
                new MapSqlParameterSource("cartId", cartId)
                        .addValue("productId", productId)
                        .addValue("quantity", quantity)) == 1;
    }

    /** @return true if the line existed and was deleted */
    public boolean deleteLine(long cartId, long productId) {
        return jdbc.update("DELETE FROM cart_item WHERE cart_id = :cartId AND product_id = :productId",
                new MapSqlParameterSource("cartId", cartId).addValue("productId", productId)) == 1;
    }

    /** product id to quantity for every line of the cart, locking the lines until commit. The caller holds the cart row. */
    public java.util.Map<Long, Integer> lockLineQuantities(long cartId) {
        java.util.Map<Long, Integer> quantities = new java.util.LinkedHashMap<>();
        jdbc.query("SELECT product_id, quantity FROM cart_item WHERE cart_id = :cartId ORDER BY product_id FOR UPDATE",
                new MapSqlParameterSource("cartId", cartId),
                rs -> {
                    quantities.put(rs.getLong("product_id"), rs.getInt("quantity"));
                });
        return quantities;
    }

    public List<LineRow> findLines(long cartId) {
        return jdbc.query("""
                        SELECT p.slug, p.name, p.unit_label, p.image_url, p.price_paise, p.mrp_paise,
                               p.stock_qty, p.active, ci.quantity, ci.price_at_add_paise
                        FROM cart_item ci
                        JOIN product p ON p.id = ci.product_id
                        WHERE ci.cart_id = :cartId
                        ORDER BY ci.added_at, p.id
                        """,
                new MapSqlParameterSource("cartId", cartId), LINE_MAPPER);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
