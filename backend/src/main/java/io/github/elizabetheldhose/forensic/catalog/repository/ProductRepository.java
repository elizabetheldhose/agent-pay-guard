package io.github.elizabetheldhose.forensic.catalog.repository;

import io.github.elizabetheldhose.forensic.catalog.entity.ProductEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ProductRepository extends JpaRepository<ProductEntity, Long> {
    Page<ProductEntity> findAllByActiveTrue(Pageable pageable);
    Page<ProductEntity> findAllByActiveTrueAndCategory_Slug(String slug, Pageable pageable);
    Optional<ProductEntity> findBySlugAndActiveTrue(String slug);
}
