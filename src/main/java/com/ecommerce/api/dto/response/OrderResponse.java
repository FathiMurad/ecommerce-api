package com.ecommerce.api.dto.response;

import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.OrderItem;
import com.ecommerce.api.entity.enums.OrderStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Response payload representing a complete customer order and its purchased line items.
 */
public record OrderResponse(
        Long id,
        String trackingNumber,
        String customerName,
        String customerEmail,
        String shippingAddress,
        OrderStatus status,
        BigDecimal totalAmount,
        List<OrderItemResponse> items,
        LocalDateTime createdAt
) {
    public static OrderResponse fromEntity(Order order) {
        return fromEntity(order, true);
    }

    public static OrderResponse fromEntity(Order order, boolean includeCustomerDetails) {
        Objects.requireNonNull(order, "Order entity cannot be null");

        List<OrderItemResponse> itemResponses = new ArrayList<>();
        if (order.getItems() != null) {
            for (OrderItem item : order.getItems()) {
                itemResponses.add(OrderItemResponse.fromEntity(item));
            }
        }

        return new OrderResponse(
                order.getId(),
                order.getTrackingNumber(),
                includeCustomerDetails ? order.getCustomerName() : null,
                includeCustomerDetails ? order.getCustomerEmail() : null,
                includeCustomerDetails ? order.getShippingAddress() : null,
                order.getStatus(),
                order.getTotalAmount(),
                Collections.unmodifiableList(itemResponses),
                order.getCreatedAt()
        );
    }
}
