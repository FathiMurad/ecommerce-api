package com.ecommerce.api.entity.enums;

/**
 * Defines settlement and authorization states of a payment transaction attempt.
 */
public enum PaymentStatus {
    PENDING,
    COMPLETED,
    FAILED,
    REFUNDED
}
