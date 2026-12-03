package io.github.elizabetheldhose.forensic.catalog.repository;

import io.github.elizabetheldhose.forensic.catalog.dto.ProductListDto;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

/**
 * Typo-tolerant catalog search over product name and category name (never descriptions, which are
 * seller-written text). Public catalog data only.
 *
 * <p>A product matches when its name, or its category name, starts with the query or has a word that does
 * (ILIKE), or is close to it by trigram word similarity. Results are ordered: name-prefix matches first, then
 * the best similarity, then popularity, then id. Only active products are returned; stock 0 is kept.
 */
@Repository
public class ProductSearchRepository {
    /**
     * Minimum {@code word_similarity} for a fuzzy match. PostgreSQL's own default is 0.6, which rejects a
     * one-letter typo like "tomoto" for "Tomato" (about 0.57). Set at the midpoint between the best unrelated word (0.286) and the weakest typo (0.429) in the seed catalog; see
     * CatalogSearchThresholdTest for the measured scores of typos and unrelated words.
     */
    public static final double WORD_SIMILARITY_THRESHOLD = 0.35;

    public record Found(List<ProductListDto> items, long total) {}

    private static final RowMapper<ProductListDto> MAPPER = (rs, n) -> new ProductListDto(
            rs.getLong("id"), rs.getString("slug"), rs.getString("name"), rs.getString("category_slug"),
            rs.getString("category_name"), rs.getString("unit_label"), rs.getInt("price_paise"),
            (Integer) rs.getObject("mrp_paise"), rs.getString("image_url"), rs.getInt("stock_qty"),
            rs.getBigDecimal("rating"), rs.getInt("rating_count"));

    // Fixed SQL: user input only ever travels as a bound parameter. ESCAPE '\' pairs with escapeLike().
    private static final String FROM = " FROM product p JOIN category c ON c.id = p.category_id ";

    private static final String MATCH = """
             p.active
             AND (p.name ILIKE :prefix ESCAPE '\\' OR p.name ILIKE :wordPrefix ESCAPE '\\'
               OR c.name ILIKE :prefix ESCAPE '\\' OR c.name ILIKE :wordPrefix ESCAPE '\\'
               OR :q <% p.name OR :q <% c.name)
            """;

    private static final String SELECT = """
            SELECT p.id, p.slug, p.name, c.slug AS category_slug, c.name AS category_name, p.unit_label,
                   p.price_paise, p.mrp_paise, p.image_url, p.stock_qty, p.rating, p.rating_count
            """;

    private static final String ORDER = """
             ORDER BY CASE WHEN p.name ILIKE :prefix ESCAPE '\\' THEN 0 ELSE 1 END,
                      GREATEST(word_similarity(:q, p.name), word_similarity(:q, c.name)) DESC,
                      p.rating_count DESC, p.rating DESC, p.id ASC
             LIMIT :limit OFFSET :offset
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public ProductSearchRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * {@code set_config(..., is_local = true)} lasts only for the current transaction, and the JDBC template
     * would otherwise auto-commit each statement on its own, silently reverting the threshold to PostgreSQL's
     * 0.6 default before the query ran. So the setting, the page query and the count query all run in this one
     * transaction, on one connection.
     *
     * @param q already trimmed and length-checked by the caller
     * @param categorySlug optional category filter
     */
    public Found search(String q, String categorySlug, int page, int size) {
        return search(q, categorySlug, page, size, List.of());
    }

    /** @param hiddenCategories categories left out of the results (the demo's assistant-only listings); empty = none */
    @Transactional(readOnly = true)
    public Found search(String q, String categorySlug, int page, int size, Collection<String> hiddenCategories) {
        jdbc.queryForObject("SELECT set_config('pg_trgm.word_similarity_threshold', :threshold, true)",
                new MapSqlParameterSource("threshold", Double.toString(WORD_SIMILARITY_THRESHOLD)), String.class);

        String categoryFilter = categorySlug == null ? "" : " AND c.slug = :category ";
        if (!hiddenCategories.isEmpty()) {
            categoryFilter += " AND c.slug NOT IN (:hidden) ";
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("q", q)
                .addValue("prefix", escapeLike(q) + "%")
                .addValue("wordPrefix", "% " + escapeLike(q) + "%")
                .addValue("limit", size)
                .addValue("offset", (long) page * size);
        if (categorySlug != null) {
            params.addValue("category", categorySlug);
        }
        if (!hiddenCategories.isEmpty()) {
            params.addValue("hidden", hiddenCategories);
        }

        Long total = jdbc.queryForObject("SELECT count(*)" + FROM + " WHERE " + MATCH + categoryFilter, params,
                Long.class);
        List<ProductListDto> items = jdbc.query(
                SELECT + FROM + " WHERE " + MATCH + categoryFilter + ORDER, params, MAPPER);
        return new Found(items, total == null ? 0 : total);
    }

    /** Makes %, _ and \ match themselves in a LIKE pattern. */
    static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
