package com.ecommerce.api.scheduler;

import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.enums.OrderStatus;
import com.ecommerce.api.repository.OrderRepository;
import com.ecommerce.api.service.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Periodically cancels stale pending orders to release reserved product inventory back to the catalog.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PendingOrderExpiryJob {

    private static final int EXPIRY_MINUTES = 30;
    private static final int BATCH_SIZE = 100;

    private final OrderRepository orderRepository;
    private final OrderService orderService;

    @Scheduled(
            initialDelayString = "${app.scheduler.pending-order-expiry.initial-delay:PT1M}",
            fixedDelayString = "${app.scheduler.pending-order-expiry.fixed-delay:PT5M}"
    )
    public void cancelExpiredPendingOrders() {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(EXPIRY_MINUTES);
        int cancelledCount = 0;
        List<Order> expiredBatch;
        int cancelledInBatch;

        do {
            expiredBatch = orderRepository.findByStatusAndCreatedAtBefore(
                    OrderStatus.PENDING,
                    cutoff,
                    PageRequest.of(0, BATCH_SIZE)
            );
            cancelledInBatch = 0;

            for (Order order : expiredBatch) {
                try {
                    if (orderService.cancelIfPending(order.getTrackingNumber())) {
                        cancelledCount++;
                        cancelledInBatch++;
                        log.info("Cancelled expired PENDING orderId={} created at {}", order.getId(), order.getCreatedAt());
                    }
                } catch (Exception ex) {
                    log.error("Failed to cancel expired PENDING orderId={}: {}", order.getId(), ex.getMessage(), ex);
                }
            }

            // Stop if no orders were cancelled in this batch to avoid an infinite loop on persistent failures
        } while (!expiredBatch.isEmpty() && cancelledInBatch > 0);

        if (cancelledCount > 0) {
            log.info("PendingOrderExpiryJob cancelled {} expired PENDING orders", cancelledCount);
        }
    }
}
