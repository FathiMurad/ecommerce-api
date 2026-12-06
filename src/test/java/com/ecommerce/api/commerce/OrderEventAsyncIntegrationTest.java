package com.ecommerce.api.commerce;

import com.ecommerce.api.config.AsyncConfig;
import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.event.OrderPlacedEvent;
import com.ecommerce.api.repository.OrderRepository;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.util.IntegrationTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.ecommerce.api.util.IntegrationTestSupport.HEADER_CART_TOKEN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying transactional event publication and asynchronous listener execution.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OrderEventAsyncIntegrationTest.AsyncEventTestConfig.class)
class OrderEventAsyncIntegrationTest {

    private static final String ORDERS_CHECKOUT_URL = "/api/orders/checkout";
    private static final String FIELD_TRACKING_NUMBER = "trackingNumber";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AsyncEventProbe eventProbe;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private IntegrationTestSupport testSupport;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String createdTrackingNumber;
    private Long usedProductId;

    @BeforeEach
    void setUp() {
        eventProbe.reset();
        createdTrackingNumber = null;
        usedProductId = null;
    }

    @AfterEach
    void tearDown() {
        if (createdTrackingNumber != null) {
            orderRepository.delete(orderRepository.getByTrackingNumberOrThrow(createdTrackingNumber));
        }
        if (usedProductId != null) {
            productRepository.findById(usedProductId).ifPresent(product -> {
                product.setStockQuantity(product.getStockQuantity() + 1);
                productRepository.save(product);
            });
        }
    }

    @Test
    @DisplayName("Should dispatch OrderPlacedEvent after transaction commit and process on dedicated thread pool")
    void shouldDispatchAndProcessOrderPlacedEventAsynchronously() throws Exception {
        usedProductId = testSupport.resolveProductWithMinimumStock(1);
        String cartToken = testSupport.createGuestCartWithItem(mockMvc, usedProductId, 1);

        CheckoutRequest checkoutRequest = new CheckoutRequest(
                "Event Tester",
                "async.tester@example.com",
                "Rabin St 12, Haifa"
        );
        MvcResult checkoutResult = mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .header(HEADER_CART_TOKEN, cartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkoutRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$." + FIELD_TRACKING_NUMBER).isString())
                .andReturn();

        JsonNode checkoutNode = objectMapper.readTree(checkoutResult.getResponse().getContentAsString());
        createdTrackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();

        boolean completed = eventProbe.awaitCompletion();
        assertThat(completed).isTrue();
        assertThat(eventProbe.getProcessedCount()).isGreaterThanOrEqualTo(1);

        OrderPlacedEvent capturedEvent = eventProbe.getLastEvent();
        assertThat(capturedEvent).isNotNull();
        assertThat(capturedEvent.trackingNumber()).isEqualTo(createdTrackingNumber);
        assertThat(capturedEvent.customerEmail()).isEqualTo("async.tester@example.com");
        assertThat(capturedEvent.customerName()).isEqualTo("Event Tester");

        String workerThread = eventProbe.getWorkerThreadName();
        assertThat(workerThread).isNotNull();
        assertThat(workerThread).startsWith("order-event-");
    }

    @TestConfiguration
    static class AsyncEventTestConfig {

        @Bean
        AsyncEventProbe asyncEventProbe() {
            return new AsyncEventProbe();
        }
    }

    static class AsyncEventProbe {

        private final AtomicInteger processedCount = new AtomicInteger(0);
        private final AtomicReference<OrderPlacedEvent> lastEvent = new AtomicReference<>();
        private final AtomicReference<String> workerThreadName = new AtomicReference<>();
        private volatile CountDownLatch latch = new CountDownLatch(1);

        @Async(AsyncConfig.ORDER_ASYNC_EXECUTOR)
        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        public void onOrderPlaced(OrderPlacedEvent event) {
            workerThreadName.set(Thread.currentThread().getName());
            lastEvent.set(event);
            processedCount.incrementAndGet();
            latch.countDown();
        }

        void reset() {
            processedCount.set(0);
            lastEvent.set(null);
            workerThreadName.set(null);
            latch = new CountDownLatch(1);
        }

        boolean awaitCompletion() throws InterruptedException {
            return latch.await(5, TimeUnit.SECONDS);
        }

        int getProcessedCount() {
            return processedCount.get();
        }

        OrderPlacedEvent getLastEvent() {
            return lastEvent.get();
        }

        String getWorkerThreadName() {
            return workerThreadName.get();
        }
    }
}
