package io.github.elizabetheldhose.forensic.catalog.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "seller")
public class SellerEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 120)
    private String name;

    @Column(nullable = false)
    private boolean verified;

    @Column(name = "created_at", insertable = false, updatable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    protected SellerEntity() {}

    public SellerEntity(String name, boolean verified) {
        this.name = name;
        this.verified = verified;
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public boolean isVerified() { return verified; }
    public Instant getCreatedAt() { return createdAt; }
}
