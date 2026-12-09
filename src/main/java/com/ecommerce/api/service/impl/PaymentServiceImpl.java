package com.ecommerce.api.service.impl;

import com.ecommerce.api.constant.MetricNames;
import com.ecommerce.api.constant.MoneyConstants;
import com.ecommerce.api.constant.PaymentConstants;
import com.ecommerce.api.dto.request.PaymentRequest;
import com.ecommerce.api.dto.response.PaymentResponse;
import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.Payment;
import com.ecommerce.api.entity.User;
import com.ecommerce.api.entity.enums.OrderStatus;
import com.ecommerce.api.entity.enums.PaymentMethod;
import com.ecommerce.api.entity.enums.PaymentStatus;
import com.ecommerce.api.exception.BusinessRuleViolationException;
import com.ecommerce.api.exception.ConflictException;
import com.ecommerce.api.repository.OrderRepository;
import com.ecommerce.api.repository.PaymentRepository;
import com.ecommerce.api.security.OrderAccessPolicy;
import com.ecommerce.api.service.OrderService;
import com.ecommerce.api.service.PaymentService;
import com.ecommerce.api.util.PublicIdGenerator;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Service implementation handling simulated payment gateway processing, retry limits, and order status updates.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
class PaymentServiceImpl implements PaymentService {

    private static final int MAX_FAILED_ATTEMPTS = 5;

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderService orderService;
    private final OrderAccessPolicy orderAccessPolicy;
    private final MeterRegistry meterRegistry;

    private record Outcome(
            PaymentStatus paymentStatus,
            OrderStatus orderStatusOrNull,
            String failureReason,
            String metricLabel
    ) {
    }

    @Override
    @Transactional
    public PaymentResponse processPayment(String trackingNumber, PaymentRequest request, User viewer) {
        Objects.requireNonNull(trackingNumber, "Tracking number cannot be null.");
        Objects.requireNonNull(request, "Payment request cannot be null.");
        Objects.requireNonNull(request.paymentMethod(), "Payment method is required.");

        Order order = orderRepository.getByTrackingNumberOrThrow(trackingNumber.trim());
        orderAccessPolicy.assertCanAccess(order, viewer);
        validateOrderPayable(order, request);

        Payment payment = resolvePayment(order);
        int currentFailures = payment.getFailedAttempts() != null ? payment.getFailedAttempts() : 0;
        if (currentFailures >= MAX_FAILED_ATTEMPTS) {
            throw new ConflictException(
                    "Maximum payment retry attempts (" + MAX_FAILED_ATTEMPTS + ") exceeded for order."
            );
        }

        Timer.Sample sample = Timer.start(meterRegistry);
        String outcomeLabel = "error";
        try {
            BigDecimal chargeAmount = order.getTotalAmount().setScale(MoneyConstants.SCALE, RoundingMode.HALF_UP);

            payment.setTransactionId(PublicIdGenerator.generateTransactionId());
            payment.setAmount(chargeAmount);
            payment.setPaymentMethod(request.paymentMethod());

            Outcome outcome = evaluateGatewayOutcome(request);

            PaymentResponse response = finalizePayment(payment, order, outcome, currentFailures);
            outcomeLabel = outcome.metricLabel();
            return response;
        } finally {
            sample.stop(meterRegistry.timer(MetricNames.PAYMENT_PROCESSING_TIME, "outcome", outcomeLabel));
            meterRegistry.counter(MetricNames.PAYMENTS_PROCESSED, "outcome", outcomeLabel).increment();
        }
    }

    private Outcome evaluateGatewayOutcome(PaymentRequest request) {
        boolean isCardPayment = request.paymentMethod() == PaymentMethod.CREDIT_CARD
                || request.paymentMethod() == PaymentMethod.DEBIT_CARD;
        boolean isDeclined = isCardPayment
                && request.cardNumber() != null
                && request.cardNumber().endsWith(PaymentConstants.TEST_DECLINE_CARD_SUFFIX);

        if (isDeclined) {
            return new Outcome(
                    PaymentStatus.FAILED,
                    null,
                    "Card declined by issuing bank (insufficient funds / test decline)",
                    "declined"
            );
        }

        return new Outcome(PaymentStatus.COMPLETED, OrderStatus.CONFIRMED, null, "approved");
    }

    private PaymentResponse finalizePayment(Payment payment, Order order, Outcome outcome, int currentFailures) {
        payment.setStatus(outcome.paymentStatus());
        payment.setFailureReason(outcome.failureReason());

        if (outcome.paymentStatus() == PaymentStatus.FAILED) {
            int updatedFailures = currentFailures + 1;
            payment.setFailedAttempts(updatedFailures);
            log.warn(
                    "Payment declined for orderId={}, transactionId={}, attempt={}",
                    order.getId(),
                    payment.getTransactionId(),
                    updatedFailures
            );
        } else {
            log.info(
                    "Payment completed successfully for orderId={}, transactionId={}, amount={}",
                    order.getId(),
                    payment.getTransactionId(),
                    payment.getAmount()
            );
        }

        Payment savedPayment = paymentRepository.save(payment);

        if (outcome.orderStatusOrNull() != null) {
            orderService.updateOrderStatus(order.getTrackingNumber(), outcome.orderStatusOrNull());
        } else if (outcome.paymentStatus() == PaymentStatus.FAILED
                && savedPayment.getFailedAttempts() != null
                && savedPayment.getFailedAttempts() >= MAX_FAILED_ATTEMPTS) {
            log.warn(
                    "Maximum payment retry attempts ({}) reached for orderId={}. Cancelling order and restoring stock.",
                    MAX_FAILED_ATTEMPTS,
                    order.getId()
            );
            orderService.updateOrderStatus(order.getTrackingNumber(), OrderStatus.CANCELLED);
        }

        return PaymentResponse.fromEntity(savedPayment);
    }

    private void validateOrderPayable(Order order, PaymentRequest request) {
        if (order.getStatus() != OrderStatus.PENDING) {
            throw new ConflictException("Cannot process payment for an order with status: " + order.getStatus());
        }

        if (request.amount() != null && request.amount().compareTo(order.getTotalAmount()) != 0) {
            throw new BusinessRuleViolationException(
                    "Payment amount (" + request.amount() + ") does not match order total (" + order.getTotalAmount() + ")."
            );
        }
    }

    private Payment resolvePayment(Order order) {
        return paymentRepository.findByOrderId(order.getId())
                .orElseGet(() -> Payment.builder().order(order).build());
    }
}
