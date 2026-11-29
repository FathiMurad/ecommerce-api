package com.ecommerce.api.dto.request;

import com.ecommerce.api.entity.enums.OrderStatus;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

/**
 * Request payload for administrative order status updates.
 */
@Builder
public record UpdateOrderStatusRequest(
        @NotNull(message = "Order status is mandatory")
        OrderStatus status
) {
}
