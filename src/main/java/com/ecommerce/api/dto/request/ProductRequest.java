package com.ecommerce.api.dto.request;

import com.ecommerce.api.constant.MoneyConstants;
import com.ecommerce.api.entity.Product;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.math.BigDecimal;
import java.util.List;

/**
 * Request payload for creating or updating a catalog product.
 */
@Builder
public record ProductRequest(
        @NotBlank(message = "Product name is mandatory")
        @Size(max = Product.NAME_MAX_LENGTH, message = "Product name must not exceed {max} characters")
        String name,

        @Size(max = Product.DESCRIPTION_MAX_LENGTH, message = "Description must not exceed {max} characters")
        String description,

        @NotNull(message = "Price is mandatory")
        @DecimalMin(value = "0.01", message = "Price must be strictly positive")
        @Digits(
                integer = MoneyConstants.PRECISION - MoneyConstants.SCALE,
                fraction = MoneyConstants.SCALE,
                message = "Price cannot exceed 10 integer digits and 2 decimal places"
        )
        BigDecimal price,

        @NotNull(message = "Stock quantity is mandatory")
        @Min(value = 0, message = "Stock quantity cannot be negative")
        Integer stockQuantity,

        @NotNull(message = "Category ID is mandatory")
        Long categoryId,

        List<String> imageUrls
) {
}
