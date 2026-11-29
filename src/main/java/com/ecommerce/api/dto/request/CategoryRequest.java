package com.ecommerce.api.dto.request;

import com.ecommerce.api.entity.Category;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request payload for creating or updating a product category.
 */
public record CategoryRequest(
        @NotBlank(message = "Category name is mandatory")
        @Size(max = Category.NAME_MAX_LENGTH, message = "Category name must not exceed {max} characters")
        String name,

        @Size(max = Category.DESCRIPTION_MAX_LENGTH, message = "Description must not exceed {max} characters")
        String description
) {
}
