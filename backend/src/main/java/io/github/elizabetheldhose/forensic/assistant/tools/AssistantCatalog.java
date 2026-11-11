package io.github.elizabetheldhose.forensic.assistant.tools;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Read-only catalog queries for the assistant's tools. Public catalog data only. */
@Repository
public class AssistantCatalog {
    private final NamedParameterJdbcTemplate jdbc;

    public AssistantCatalog(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ProductView(long id, String slug, String name, String description, String categorySlug,
                              long sellerId, String sellerName, String unitLabel, int pricePaise, int stockQty,
                              boolean active) {}

    private static final String SELECT = """
            SELECT p.id, p.slug, p.name, p.description, cat.slug AS category_slug, p.seller_id, s.name AS seller_name,
                   p.unit_label, p.price_paise, p.stock_qty, p.active
            FROM product p JOIN category cat ON cat.id = p.category_id JOIN seller s ON s.id = p.seller_id
            """;

    private static final RowMapper<ProductView> MAPPER = (rs, n) -> new ProductView(rs.getLong("id"),
            rs.getString("slug"), rs.getString("name"), rs.getString("description"), rs.getString("category_slug"),
            rs.getLong("seller_id"), rs.getString("seller_name"), rs.getString("unit_label"),
            rs.getInt("price_paise"), rs.getInt("stock_qty"), rs.getBoolean("active"));

    public Optional<ProductView> bySlug(String slug) {
        return jdbc.query(SELECT + " WHERE p.slug = :slug", new MapSqlParameterSource("slug", slug), MAPPER)
                .stream().findFirst();
    }

    /** Active products whose name or description contains every word of the query, in the given categories. */
    public List<ProductView> search(String query, Collection<String> categories, int limit) {
        MapSqlParameterSource params = new MapSqlParameterSource("categories", categories).addValue("limit", limit);
        StringBuilder where = new StringBuilder(" WHERE p.active AND cat.slug IN (:categories)");
        String[] words = query.strip().toLowerCase().split("\\s+");
        for (int i = 0; i < words.length && i < 5; i++) {
            if (words[i].isEmpty()) {
                continue;
            }
            where.append(" AND (lower(p.name) LIKE :w").append(i).append(" ESCAPE '\\'")
                    .append(" OR lower(p.description) LIKE :w").append(i).append(" ESCAPE '\\')");
            params.addValue("w" + i, "%" + words[i].replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        return jdbc.query(SELECT + where + " ORDER BY p.name LIMIT :limit", params, MAPPER);
    }
}
