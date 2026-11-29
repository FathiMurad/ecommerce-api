package com.ecommerce.api.dto.response;

import com.ecommerce.api.entity.OrderItem;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Response payload representing a purchased line item with its historical unit price and subtotal.
 */
public record OrderItemResponse(
        Long id,
        Long productId,
        String productName,
        Integer quantity,
        BigDecimal priceAtPurchase,
        BigDecimal subtotal
) {
    public static OrderItemResponse fromEntity(OrderItem item) {
        Objects.requireNonNull(item, "OrderItem entity cannot be null");
        Long productId = item.getProduct() != null ? item.getProduct().getId() : null;
        String productName = item.getProduct() != null ? item.getProduct().getName() : null;

        return new OrderItemResponse(
                item.getId(),
                productId,
                productName,
                item.getQuantity(),
                item.getPriceAtPurchase(),
                item.getSubtotal()
        );
    }
}
