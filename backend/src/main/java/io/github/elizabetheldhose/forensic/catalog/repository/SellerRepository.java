package io.github.elizabetheldhose.forensic.catalog.repository;

import io.github.elizabetheldhose.forensic.catalog.entity.SellerEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SellerRepository extends JpaRepository<SellerEntity, Long> {
}
