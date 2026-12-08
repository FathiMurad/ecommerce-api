package com.ecommerce.api.entity;

import com.ecommerce.api.constant.MoneyConstants;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.BatchSize;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * JPA entity representing a catalog product with pricing, inventory tracking, and gallery images.
 */
@Entity
@Table(
        name = "products",
        indexes = {
                @Index(name = "idx_product_category", columnList = "category_id")
        }
)
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class Product {

    public static final int NAME_MAX_LENGTH = 150;
    public static final int DESCRIPTION_MAX_LENGTH = 2000;
    public static final int PRICE_PRECISION = MoneyConstants.PRECISION;
    public static final int PRICE_SCALE = MoneyConstants.SCALE;

    /**
     * Batch size for loading lazily-fetched product images.
     * Mitigates the N+1 SELECT problem by instructing Hibernate to load images
     * for up to 50 parent products simultaneously using an SQL 'IN' clause.
     */
    public static final int IMAGES_BATCH_SIZE = 50;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Setter(AccessLevel.NONE)
    private Long id;

    @Column(nullable = false, length = NAME_MAX_LENGTH)
    private String name;

    @Column(length = DESCRIPTION_MAX_LENGTH)
    private String description;

    @Column(nullable = false, precision = PRICE_PRECISION, scale = PRICE_SCALE)
    private BigDecimal price;

    @Column(nullable = false)
    private Integer stockQuantity;

    @Version
    @Setter(AccessLevel.NONE)
    private Integer version;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false)
    private Category category;

    @BatchSize(size = IMAGES_BATCH_SIZE)
    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @Builder.Default
    private List<ProductImage> images = new ArrayList<>();

    public void addImage(ProductImage image) {
        if (image == null) {
            return;
        }

        this.images.add(image);
        image.setProduct(this);
    }

    public void replaceImages(List<ProductImage> newImages) {
        for (ProductImage existing : this.images) {
            if (existing != null) {
                existing.setProduct(null);
            }
        }
        this.images.clear();

        if (newImages != null) {
            newImages.forEach(this::addImage);
        }
    }
}
