package com.ecommerce.api.dto.response;

import com.ecommerce.api.entity.ProductImage;

import java.util.Objects;

/**
 * Response payload representing a product image asset and its display metadata.
 */
public record ProductImageResponse(
        Long id,
        String imageUrl,
        Boolean isPrimary,
        Integer displayOrder
) {
    public static ProductImageResponse fromEntity(ProductImage image) {
        Objects.requireNonNull(image, "ProductImage entity cannot be null");
        return new ProductImageResponse(
                image.getId(),
                image.getImageUrl(),
                image.getIsPrimary(),
                image.getDisplayOrder()
        );
    }
}
