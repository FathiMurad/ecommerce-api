package com.ecommerce.api.dto.response;

import com.ecommerce.api.entity.Payment;
import com.ecommerce.api.entity.enums.PaymentMethod;
import com.ecommerce.api.entity.enums.PaymentStatus;
import lombok.Builder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Response payload representing the outcome and metadata of a payment transaction.
 */
@Builder
public record PaymentResponse(
        Long paymentId,
        String transactionId,
        String orderTrackingNumber,
        BigDecimal amount,
        PaymentStatus status,
        PaymentMethod paymentMethod,
        String failureReason,
        LocalDateTime timestamp
) {
    public static PaymentResponse fromEntity(Payment payment) {
        Objects.requireNonNull(payment, "Payment entity cannot be null");
        String trackingNumber = payment.getOrder() != null ? payment.getOrder().getTrackingNumber() : null;

        return new PaymentResponse(
                payment.getId(),
                payment.getTransactionId(),
                trackingNumber,
                payment.getAmount(),
                payment.getStatus(),
                payment.getPaymentMethod(),
                payment.getFailureReason(),
                payment.getCreatedAt()
        );
    }
}
