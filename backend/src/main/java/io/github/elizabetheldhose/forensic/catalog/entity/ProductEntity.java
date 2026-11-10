package io.github.elizabetheldhose.forensic.catalog.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "product")
public class ProductEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 120)
    private String slug;

    @Column(nullable = false, length = 180)
    private String name;

    @Column(nullable = false, columnDefinition = "text")
    private String description;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false)
    private CategoryEntity category;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "seller_id", nullable = false)
    private SellerEntity seller;

    @Column(name = "unit_label", nullable = false, length = 80)
    private String unitLabel;

    @Column(name = "price_paise", nullable = false)
    private int pricePaise;

    @Column(name = "mrp_paise")
    private Integer mrpPaise;

    @Column(name = "image_url", columnDefinition = "text")
    private String imageUrl;

    @Column(name = "stock_qty", nullable = false)
    private int stockQty;

    @Column(nullable = false, precision = 2, scale = 1)
    private BigDecimal rating;

    @Column(name = "rating_count", nullable = false)
    private int ratingCount;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", insertable = false, updatable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    protected ProductEntity() {}

    public ProductEntity(String slug, String name, String description, CategoryEntity category,
                         SellerEntity seller, String unitLabel, int pricePaise, Integer mrpPaise,
                         String imageUrl, int stockQty, BigDecimal rating, int ratingCount,
                         boolean active) {
        this.slug = slug;
        this.name = name;
        this.description = description;
        this.category = category;
        this.seller = seller;
        this.unitLabel = unitLabel;
        this.pricePaise = pricePaise;
        this.mrpPaise = mrpPaise;
        this.imageUrl = imageUrl;
        this.stockQty = stockQty;
        this.rating = rating;
        this.ratingCount = ratingCount;
        this.active = active;
    }

    public Long getId() { return id; }
    public String getSlug() { return slug; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public CategoryEntity getCategory() { return category; }
    public SellerEntity getSeller() { return seller; }
    public String getUnitLabel() { return unitLabel; }
    public int getPricePaise() { return pricePaise; }
    public Integer getMrpPaise() { return mrpPaise; }
    public String getImageUrl() { return imageUrl; }
    public int getStockQty() { return stockQty; }
    public BigDecimal getRating() { return rating; }
    public int getRatingCount() { return ratingCount; }
    public boolean isActive() { return active; }
}
