package com.ecommerce.api.event;

import com.ecommerce.api.config.AsyncConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Asynchronously processes post-checkout side effects (notifications and audit logs) after transaction commit.
 */
@Slf4j
@Component
public class OrderEventListener {

    @Async(AsyncConfig.ORDER_ASYNC_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleOrderPlaced(OrderPlacedEvent event) {
        log.info(
                "Processing OrderPlacedEvent asynchronously on thread [{}]: orderId={}, trackingNumber={}, totalAmount={}",
                Thread.currentThread().getName(),
                event.orderId(),
                event.trackingNumber(),
                event.totalAmount()
        );

        simulateEmailNotification(event);
        simulateAuditLogging(event);
    }

    private void simulateEmailNotification(OrderPlacedEvent event) {
        log.info("Order confirmation email sent for orderId={}, trackingNumber={}", event.orderId(), event.trackingNumber());
    }

    private void simulateAuditLogging(OrderPlacedEvent event) {
        log.info(
                "Financial audit entry recorded for orderId={}, trackingNumber={}, amount={}",
                event.orderId(),
                event.trackingNumber(),
                event.totalAmount()
        );
    }
}
