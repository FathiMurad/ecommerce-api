package com.ecommerce.api.constant;

/**
 * Defines Micrometer metric names used across order and payment workflows.
 */
public final class MetricNames {

    public static final String ORDERS_CREATED = "ecommerce.orders.created";
    public static final String ORDERS_CONFIRMED = "ecommerce.orders.confirmed";
    public static final String ORDERS_CANCELLED = "ecommerce.orders.cancelled";
    public static final String PAYMENTS_PROCESSED = "ecommerce.payments.processed";
    public static final String PAYMENT_PROCESSING_TIME = "ecommerce.payment.processing.time";

    private MetricNames() {
    }
}
