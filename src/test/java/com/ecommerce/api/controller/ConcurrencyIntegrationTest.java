package com.ecommerce.api.controller;

import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.dto.request.PaymentRequest;
import com.ecommerce.api.entity.Category;
import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.entity.enums.OrderStatus;
import com.ecommerce.api.entity.enums.PaymentMethod;
import com.ecommerce.api.entity.enums.PaymentStatus;
import com.ecommerce.api.repository.CartRepository;
import com.ecommerce.api.repository.CategoryRepository;
import com.ecommerce.api.repository.OrderRepository;
import com.ecommerce.api.repository.PaymentRepository;
import com.ecommerce.api.repository.ProductRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying concurrency safety, overselling prevention, and idempotency under parallel load.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ConcurrencyIntegrationTest {

    private static final String CART_ITEMS_URL = "/api/cart/items";
    private static final String ORDERS_CHECKOUT_URL = "/api/orders/checkout";
    private static final String PAYMENTS_ORDERS_URL = "/api/payments/orders/";

    private static final String HEADER_CART_TOKEN = "X-Cart-Token";

    private static final String FIELD_ID = "id";
    private static final String FIELD_CART_TOKEN = "cartToken";
    private static final String FIELD_TRACKING_NUMBER = "trackingNumber";
    private static final String FIELD_TOTAL_AMOUNT = "totalAmount";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private CartRepository cartRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private List<Long> createdProductIds;
    private List<String> createdCartTokens;
    private ConcurrentLinkedQueue<String> createdTrackingNumbers;

    @BeforeEach
    void setUp() {
        createdProductIds = new ArrayList<>();
        createdCartTokens = new ArrayList<>();
        createdTrackingNumbers = new ConcurrentLinkedQueue<>();
    }

    @AfterEach
    void tearDown() {
        for (String trackingNumber : createdTrackingNumbers) {
            Order order = orderRepository.getByTrackingNumberOrThrow(trackingNumber);
            paymentRepository.findByOrderId(order.getId()).ifPresent(paymentRepository::delete);
            orderRepository.delete(order);
        }

        for (String cartToken : createdCartTokens) {
            cartRepository.findByCartTokenWithItems(cartToken).ifPresent(cartRepository::delete);
        }

        for (Long productId : createdProductIds) {
            productRepository.findById(productId).ifPresent(productRepository::delete);
        }
    }

    private Category resolveCategory() {
        return categoryRepository.findAll().stream()
                .findFirst()
                .orElseGet(() -> categoryRepository.save(Category.builder()
                        .name("Concurrency Test Category")
                        .description("Temporary category")
                        .build()));
    }

    private Product createTestProduct(String name, String description, BigDecimal price, int initialStock) {
        Product saved = productRepository.saveAndFlush(Product.builder()
                .name(name)
                .description(description)
                .price(price)
                .stockQuantity(initialStock)
                .category(resolveCategory())
                .images(Collections.emptyList())
                .build());
        createdProductIds.add(saved.getId());
        return saved;
    }

    private String createGuestCartWithItem(Long productId, String clientIp) throws Exception {
        AddToCartRequest addRequest = new AddToCartRequest(productId, 1);
        MvcResult addResult = mockMvc.perform(post(CART_ITEMS_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(addRequest))
                        .with(request -> {
                            request.setRemoteAddr(clientIp);
                            return request;
                        }))
                .andExpect(status().isOk())
                .andReturn();

        String cartToken = objectMapper.readTree(addResult.getResponse().getContentAsString())
                .path(FIELD_CART_TOKEN)
                .asText();
        createdCartTokens.add(cartToken);
        return cartToken;
    }

    @FunctionalInterface
    private interface IndexedTask {
        void run(int index) throws Exception;
    }

    private void executeConcurrently(int threadCount, IndexedTask task) throws InterruptedException {
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(threadCount)) {
            for (int i = 0; i < threadCount; i++) {
                final int index = i;
                executor.submit(() -> {
                    readyLatch.countDown();
                    try {
                        startLatch.await();
                        task.run(index);
                    } catch (Throwable t) {
                        errors.add(t);
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }

            assertThat(readyLatch.await(5, TimeUnit.SECONDS)).isTrue();
            startLatch.countDown();
            assertThat(doneLatch.await(15, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(errors).isEmpty();
    }

    @Test
    @DisplayName("Atomic Stock Update: Prevent overselling and false version collisions when multiple threads checkout in parallel")
    void shouldPreventOversellingWhenMultipleThreadsCheckoutInParallel() throws Exception {
        int initialStock = 3;
        int concurrentUsers = 10;

        Product limitedProduct = createTestProduct(
                "Limited Edition RTX 5090",
                "Exclusive limited stock item",
                new BigDecimal("1999.99"),
                initialStock
        );
        Long productId = limitedProduct.getId();

        List<String> cartTokens = new ArrayList<>();
        for (int i = 0; i < concurrentUsers; i++) {
            cartTokens.add(createGuestCartWithItem(productId, "192.168.100." + i));
        }

        AtomicInteger successCount = new AtomicInteger();
        ConcurrentLinkedQueue<String> conflictBodies = new ConcurrentLinkedQueue<>();
        AtomicInteger unexpectedStatusCount = new AtomicInteger();

        executeConcurrently(concurrentUsers, index -> {
            CheckoutRequest checkoutRequest = new CheckoutRequest(
                    "Concurrent Buyer " + index,
                    "buyer" + index + "@concurrency.com",
                    "Main Street " + (100 + index) + ", Tel Aviv"
            );

            MvcResult result = mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                            .header(HEADER_CART_TOKEN, cartTokens.get(index))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(checkoutRequest))
                            .with(request -> {
                                request.setRemoteAddr("192.168.100." + index);
                                return request;
                            }))
                    .andReturn();

            int statusCode = result.getResponse().getStatus();
            if (statusCode == 201) {
                successCount.incrementAndGet();
                String trackingNumber = objectMapper.readTree(result.getResponse().getContentAsString())
                        .path(FIELD_TRACKING_NUMBER)
                        .asText();
                createdTrackingNumbers.add(trackingNumber);
            } else if (statusCode == 409) {
                conflictBodies.add(result.getResponse().getContentAsString());
            } else {
                unexpectedStatusCount.incrementAndGet();
            }
        });

        assertThat(successCount.get()).isEqualTo(initialStock);
        assertThat(conflictBodies)
                .hasSize(concurrentUsers - initialStock)
                .allSatisfy(body -> assertThat(body).contains("Insufficient stock"));
        assertThat(unexpectedStatusCount.get()).isZero();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isZero();
    }

    @Test
    @DisplayName("Duplicate concurrent checkout on the exact same cart token persists one order and empties cart")
    void shouldCreateSingleOrderWhenConcurrentCheckoutsUseSameCart() throws Exception {
        Product product = createTestProduct(
                "Single Cart Race Test Item",
                "Concurrency guard verification",
                new BigDecimal("50.00"),
                10
        );
        Long productId = product.getId();
        long ordersBefore = orderRepository.count();

        String cartToken = createGuestCartWithItem(productId, "192.168.150.1");
        String raceEmail = "doubleclick-" + UUID.randomUUID() + "@example.com";

        AtomicInteger createdCount = new AtomicInteger();
        AtomicInteger clientErrorCount = new AtomicInteger();
        AtomicInteger unexpectedCount = new AtomicInteger();

        executeConcurrently(2, index -> {
            CheckoutRequest checkoutRequest = new CheckoutRequest(
                    "Double Click Buyer",
                    raceEmail,
                    "Rothschild 1, Tel Aviv"
            );

            MvcResult result = mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                            .header(HEADER_CART_TOKEN, cartToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(checkoutRequest))
                            .with(request -> {
                                request.setRemoteAddr("192.168.150." + (10 + index));
                                return request;
                            }))
                    .andReturn();

            int status = result.getResponse().getStatus();
            if (status == 201) {
                createdCount.incrementAndGet();
                String trackingNumber = objectMapper.readTree(result.getResponse().getContentAsString())
                        .path(FIELD_TRACKING_NUMBER)
                        .asText();
                createdTrackingNumbers.add(trackingNumber);
            } else if (status >= 400 && status < 500) {
                clientErrorCount.incrementAndGet();
            } else {
                unexpectedCount.incrementAndGet();
            }
        });

        assertThat(createdCount.get())
                .as("Exactly one checkout must succeed")
                .isEqualTo(1);
        assertThat(clientErrorCount.get())
                .as("Duplicate concurrent checkout must fail with 4xx")
                .isEqualTo(1);
        assertThat(unexpectedCount.get()).isZero();
        assertThat(orderRepository.count())
                .as("Exactly one order must be persisted in DB")
                .isEqualTo(ordersBefore + 1);
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(9);
        assertThat(cartRepository.findByCartTokenWithItems(cartToken).orElseThrow().getItems())
                .as("Original cart must be empty after checkout")
                .isEmpty();
    }

    @Test
    @DisplayName("Concurrent payment requests on the same PENDING order settle at most once and reject duplicate with 409")
    void shouldSettleAtMostOnceWhenConcurrentPaymentsTargetSameOrder() throws Exception {
        Product product = createTestProduct(
                "Concurrent Payment Item",
                "Payment race test",
                new BigDecimal("75.00"),
                5
        );

        String cartToken = createGuestCartWithItem(product.getId(), "192.168.160.1");

        CheckoutRequest checkoutRequest = new CheckoutRequest(
                "Concurrent Payer",
                "payrace-" + UUID.randomUUID() + "@example.com",
                "Dizengoff 10, Tel Aviv"
        );
        MvcResult checkoutResult = mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .header(HEADER_CART_TOKEN, cartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkoutRequest))
                        .with(request -> {
                            request.setRemoteAddr("192.168.160.2");
                            return request;
                        }))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode orderNode = objectMapper.readTree(checkoutResult.getResponse().getContentAsString());
        long orderId = orderNode.path(FIELD_ID).asLong();
        String trackingNumber = orderNode.path(FIELD_TRACKING_NUMBER).asText();
        createdTrackingNumbers.add(trackingNumber);
        BigDecimal totalAmount = new BigDecimal(orderNode.path(FIELD_TOTAL_AMOUNT).asText());

        String futureExpiry = YearMonth.now().plusYears(2).format(DateTimeFormatter.ofPattern("MM/yy"));
        PaymentRequest paymentRequest = PaymentRequest.builder()
                .paymentMethod(PaymentMethod.CREDIT_CARD)
                .amount(totalAmount)
                .cardNumber("4111111111111111")
                .cardHolderName("Concurrent Payer")
                .expiryDate(futureExpiry)
                .cvv("123")
                .build();
        String paymentJson = objectMapper.writeValueAsString(paymentRequest);

        AtomicInteger okCount = new AtomicInteger();
        AtomicInteger conflictCount = new AtomicInteger();
        AtomicInteger unexpectedCount = new AtomicInteger();

        executeConcurrently(2, index -> {
            MvcResult result = mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(paymentJson)
                            .with(request -> {
                                request.setRemoteAddr("192.168.160." + (10 + index));
                                return request;
                            }))
                    .andReturn();

            int status = result.getResponse().getStatus();
            if (status == 200) {
                okCount.incrementAndGet();
            } else if (status == 409) {
                conflictCount.incrementAndGet();
            } else {
                unexpectedCount.incrementAndGet();
            }
        });

        assertThat(okCount.get())
                .as("Exactly one payment must succeed")
                .isEqualTo(1);
        assertThat(conflictCount.get())
                .as("Concurrent duplicate payment must fail with 409 Conflict")
                .isEqualTo(1);
        assertThat(unexpectedCount.get()).isZero();

        Order settledOrder = orderRepository.findById(orderId).orElseThrow();
        assertThat(settledOrder.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(paymentRepository.findByOrderId(orderId).orElseThrow().getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(4);
    }
}
