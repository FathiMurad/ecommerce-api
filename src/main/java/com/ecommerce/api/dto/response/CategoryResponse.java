package com.ecommerce.api.dto.response;

import com.ecommerce.api.entity.Category;

import java.util.Objects;

/**
 * Response payload representing product category details.
 */
public record CategoryResponse(
        Long id,
        String name,
        String description
) {
    public static CategoryResponse fromEntity(Category category) {
        Objects.requireNonNull(category, "Category entity cannot be null");
        return new CategoryResponse(
                category.getId(),
                category.getName(),
                category.getDescription()
        );
    }
}
