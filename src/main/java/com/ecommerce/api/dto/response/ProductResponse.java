package com.ecommerce.api.dto.response;

import com.ecommerce.api.entity.Product;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Response payload representing complete catalog product details, category info, and images.
 */
public record ProductResponse(
        Long id,
        String name,
        String description,
        BigDecimal price,
        Integer stockQuantity,
        Long categoryId,
        String categoryName,
        List<ProductImageResponse> images
) {
    public static ProductResponse fromEntity(Product product) {
        Objects.requireNonNull(product, "Product entity cannot be null");

        List<ProductImageResponse> imageResponses = product.getImages() == null
                ? List.of()
                : product.getImages().stream()
                .map(ProductImageResponse::fromEntity)
                .toList();

        Long categoryId = product.getCategory() != null ? product.getCategory().getId() : null;
        String categoryName = product.getCategory() != null ? product.getCategory().getName() : null;

        return new ProductResponse(
                product.getId(),
                product.getName(),
                product.getDescription(),
                product.getPrice(),
                product.getStockQuantity(),
                categoryId,
                categoryName,
                imageResponses
        );
    }
}
