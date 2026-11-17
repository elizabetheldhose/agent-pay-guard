package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.catalog.dto.ProductListDto;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * "Order again": the products a user has really paid for, most recently bought first.
 *
 * <p>There is no orders table yet, so a past order is a payment whose money moved: an APPROVED attempt
 * with execution_state SUCCEEDED, read through its frozen cart snapshot. Pending, failed, cancelled,
 * unknown and manual-review payments are not purchases and never count.
 */
@Service
public class ReorderQueryService {
    private final NamedParameterJdbcTemplate jdbc;

    public ReorderQueryService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Distinct, still-active products the user bought, newest purchase first. Current catalog data
     * is returned (price, stock), not the snapshot's, so a card shows what ordering it again costs.
     * Out-of-stock products are kept; the card shows them as sold out.
     */
    @Transactional(readOnly = true)
    public List<ProductListDto> recentProducts(long userId, int limit) {
        return jdbc.query("""
                        SELECT p.id, p.slug, p.name, c.slug AS category_slug, c.name AS category_name,
                               p.unit_label, p.price_paise, p.mrp_paise, p.image_url, p.stock_qty,
                               p.rating, p.rating_count
                        FROM (
                            SELECT l.product_id, MAX(COALESCE(pa.executed_at, pa.created_at)) AS bought_at
                            FROM payment_attempt pa
                            JOIN cart_snapshot cs ON cs.id = pa.snapshot_id AND cs.user_id = pa.user_id
                            JOIN cart_snapshot_line l ON l.snapshot_id = cs.id
                            WHERE pa.user_id = :userId
                              AND pa.state = 'APPROVED'
                              AND pa.execution_state = 'SUCCEEDED'
                            GROUP BY l.product_id
                        ) bought
                        JOIN product p ON p.id = bought.product_id AND p.active
                        JOIN category c ON c.id = p.category_id
                        ORDER BY bought.bought_at DESC, p.id
                        LIMIT :limit
                        """,
                new MapSqlParameterSource("userId", userId).addValue("limit", limit),
                (rs, n) -> new ProductListDto(rs.getLong("id"), rs.getString("slug"), rs.getString("name"),
                        rs.getString("category_slug"), rs.getString("category_name"), rs.getString("unit_label"),
                        rs.getInt("price_paise"), rs.getObject("mrp_paise", Integer.class),
                        rs.getString("image_url"), rs.getInt("stock_qty"), rs.getBigDecimal("rating"),
                        rs.getInt("rating_count")));
    }
}
