package com.ecommerce.api.dto.response;

import com.ecommerce.api.entity.CartItem;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.entity.ProductImage;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Response payload representing an individual product line item within a shopping cart.
 */
public record CartItemResponse(
        Long id,
        Long productId,
        String productName,
        BigDecimal unitPrice,
        Integer quantity,
        BigDecimal subtotal,
        String imageUrl
) {
    public static CartItemResponse fromEntity(CartItem item) {
        Objects.requireNonNull(item, "CartItem entity cannot be null");
        Product product = Objects.requireNonNull(item.getProduct(), "CartItem product cannot be null");

        return new CartItemResponse(
                item.getId(),
                product.getId(),
                product.getName(),
                product.getPrice(),
                item.getQuantity(),
                item.getSubtotal(),
                extractPrimaryImageUrl(product.getImages())
        );
    }

    private static String extractPrimaryImageUrl(List<ProductImage> images) {
        if (images == null || images.isEmpty()) {
            return null;
        }

        for (ProductImage image : images) {
            if (image != null && image.getIsPrimary()) {
                return image.getImageUrl();
            }
        }

        ProductImage firstImage = images.getFirst();
        return firstImage != null ? firstImage.getImageUrl() : null;
    }
}
