package com.ecommerce.api.dto.response;

import com.ecommerce.api.constant.MoneyConstants;
import com.ecommerce.api.entity.Cart;
import com.ecommerce.api.entity.CartItem;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;

/**
 * Response payload representing complete shopping cart details, items, and financial totals.
 */
public record CartResponse(
        Long id,
        String cartToken,
        List<CartItemResponse> items,
        BigDecimal totalAmount,
        int totalItems
) {

    public static CartResponse empty() {
        return new CartResponse(
                null,
                null,
                List.of(),
                BigDecimal.ZERO.setScale(MoneyConstants.SCALE, RoundingMode.HALF_UP),
                0
        );
    }

    public static CartResponse fromEntity(Cart cart) {
        Objects.requireNonNull(cart, "Cart entity cannot be null");

        List<CartItem> cartItems = cart.getItems();
        return new CartResponse(
                cart.getId(),
                cart.getCartToken(),
                mapItems(cartItems),
                cart.calculateTotalAmount(),
                calculateTotalItems(cartItems)
        );
    }

    private static List<CartItemResponse> mapItems(List<CartItem> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        return items.stream()
                .filter(Objects::nonNull)
                .map(CartItemResponse::fromEntity)
                .toList();
    }

    private static int calculateTotalItems(List<CartItem> items) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        return items.stream()
                .filter(Objects::nonNull)
                .map(CartItem::getQuantity)
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
                .sum();
    }
}
