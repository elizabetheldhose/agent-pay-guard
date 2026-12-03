package io.github.elizabetheldhose.forensic.catalog.repository;

import io.github.elizabetheldhose.forensic.catalog.entity.ProductEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ProductRepository extends JpaRepository<ProductEntity, Long> {
    Page<ProductEntity> findAllByActiveTrue(Pageable pageable);
    Page<ProductEntity> findAllByActiveTrueAndCategory_Slug(String slug, Pageable pageable);
    Optional<ProductEntity> findBySlugAndActiveTrue(String slug);
    /** Same as {@link #findAllByActiveTrue}, leaving out the given categories (see limely.catalog.hidden-categories). */
    Page<ProductEntity> findAllByActiveTrueAndCategory_SlugNotIn(java.util.Collection<String> hidden, Pageable pageable);

    /*
     * Best prices: active, in-stock products that really are discounted, biggest percent off first.
     * Percent off is (mrp - price) / mrp; "* 1.0" keeps the division from being integer division.
     * Ties go to the bigger absolute saving, then the lower id, so paging is stable. The ordering is
     * fixed in the query, so pass an unsorted Pageable.
     */
    String DISCOUNTED = """
            p.active = true and p.stockQty > 0 and p.mrpPaise is not null and p.mrpPaise > p.pricePaise
            """;
    String DISCOUNT_ORDER = """
            order by ((p.mrpPaise - p.pricePaise) * 1.0 / p.mrpPaise) desc,
                     (p.mrpPaise - p.pricePaise) desc,
                     p.id asc
            """;

    @Query(value = "select p from ProductEntity p join fetch p.category where " + DISCOUNTED + DISCOUNT_ORDER,
            countQuery = "select count(p) from ProductEntity p where " + DISCOUNTED)
    Page<ProductEntity> findDiscounted(Pageable pageable);

    @Query(value = "select p from ProductEntity p join fetch p.category c where c.slug = :category and "
            + DISCOUNTED + DISCOUNT_ORDER,
            countQuery = "select count(p) from ProductEntity p where p.category.slug = :category and " + DISCOUNTED)
    Page<ProductEntity> findDiscountedInCategory(@Param("category") String category, Pageable pageable);

    @Query(value = "select p from ProductEntity p join fetch p.category c where c.slug not in :hidden and "
            + DISCOUNTED + DISCOUNT_ORDER,
            countQuery = "select count(p) from ProductEntity p where p.category.slug not in :hidden and " + DISCOUNTED)
    Page<ProductEntity> findDiscountedExcluding(@Param("hidden") java.util.Collection<String> hidden, Pageable pageable);
}
