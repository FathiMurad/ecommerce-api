package com.ecommerce.api.controller;

import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.dto.request.LoginRequest;
import com.ecommerce.api.dto.request.PaymentRequest;
import com.ecommerce.api.dto.request.UpdateOrderStatusRequest;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.entity.enums.OrderStatus;
import com.ecommerce.api.entity.enums.PaymentMethod;
import com.ecommerce.api.entity.enums.PaymentStatus;
import com.ecommerce.api.repository.PaymentRepository;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.scheduler.PendingOrderExpiryJob;
import com.ecommerce.api.service.OrderService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end integration tests covering checkout, payment lifecycle, stock reservation, expiry jobs, and caching.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class OrderPaymentIntegrationTest {

    private static final String AUTH_LOGIN_URL = "/api/auth/login";
    private static final String PRODUCTS_URL = "/api/products/";
    private static final String CART_URL = "/api/cart";
    private static final String CART_ITEMS_URL = "/api/cart/items";
    private static final String ORDERS_URL = "/api/orders/";
    private static final String ORDERS_CHECKOUT_URL = "/api/orders/checkout";
    private static final String PAYMENTS_ORDERS_URL = "/api/payments/orders/";

    private static final String HEADER_CART_TOKEN = "X-Cart-Token";
    private static final String HEADER_AUTHORIZATION = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private static final String FIELD_ID = "id";
    private static final String FIELD_TOKEN = "token";
    private static final String FIELD_CART_TOKEN = "cartToken";
    private static final String FIELD_TRACKING_NUMBER = "trackingNumber";
    private static final String FIELD_TOTAL_AMOUNT = "totalAmount";

    private static final String VALID_TEST_CARD = "4111111111111111";
    private static final String DECLINED_TEST_CARD = "4580000000000000";
    private static final DateTimeFormatter EXPIRY_FORMATTER = DateTimeFormatter.ofPattern("MM/yy");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private PendingOrderExpiryJob pendingOrderExpiryJob;

    @Autowired
    private OrderService orderService;

    @Value("${app.init.admin.email}")
    private String adminEmail;

    @Value("${app.init.admin.password}")
    private String adminPassword;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String futureExpiry() {
        return YearMonth.now().plusYears(2).format(EXPIRY_FORMATTER);
    }

    private Long resolveProductWithMinimumStock(int minStock) {
        return productRepository.findByStockQuantityGreaterThan(minStock - 1, PageRequest.of(0, 1))
                .stream()
                .findFirst()
                .map(Product::getId)
                .orElseThrow(() -> new IllegalStateException("No product found with stock >= " + minStock));
    }

    private String obtainAdminToken() throws Exception {
        LoginRequest loginRequest = LoginRequest.builder()
                .email(adminEmail)
                .password(adminPassword)
                .build();

        MvcResult result = mockMvc.perform(post(AUTH_LOGIN_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path(FIELD_TOKEN)
                .asText();
    }

    private String createGuestCartWithItem(Long productId, int quantity) throws Exception {
        AddToCartRequest addRequest = new AddToCartRequest(productId, quantity);
        MvcResult addResult = mockMvc.perform(post(CART_ITEMS_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(addRequest)))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(addResult.getResponse().getContentAsString())
                .path(FIELD_CART_TOKEN)
                .asText();
    }

    private JsonNode checkoutGuestOrder(Long productId, int quantity, String customerName, String email, String address) throws Exception {
        String cartToken = createGuestCartWithItem(productId, quantity);
        CheckoutRequest checkoutRequest = new CheckoutRequest(customerName, email, address);

        MvcResult checkoutResult = mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .header(HEADER_CART_TOKEN, cartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkoutRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(checkoutResult.getResponse().getContentAsString());
    }

    private PaymentRequest buildCardPayment(BigDecimal amount, String holderName, String cardNumber, String expiryDate) {
        return PaymentRequest.builder()
                .paymentMethod(PaymentMethod.CREDIT_CARD)
                .amount(amount)
                .cardNumber(cardNumber)
                .cardHolderName(holderName)
                .expiryDate(expiryDate)
                .cvv("123")
                .build();
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("End-to-End Guest Checkout & Payment Lifecycle")
    void shouldCompleteEndToEndGuestCheckoutAndPaymentFlow() throws Exception {
        Long productId = resolveProductWithMinimumStock(2);

        // 1. Add product to a fresh guest cart
        String cartToken = createGuestCartWithItem(productId, 2);

        // 2. Perform Checkout -> Expect HTTP 201 with status PENDING
        CheckoutRequest checkoutRequest = new CheckoutRequest(
                "Guest Tester",
                "guest@example.com",
                "Allenby St 50, Tel Aviv"
        );

        MvcResult checkoutResult = mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .header(HEADER_CART_TOKEN, cartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkoutRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.trackingNumber").isString())
                .andReturn();

        JsonNode checkoutNode = objectMapper.readTree(checkoutResult.getResponse().getContentAsString());
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        // 3. Verify cart was cleared
        mockMvc.perform(get(CART_URL)
                        .header(HEADER_CART_TOKEN, cartToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(0))
                .andExpect(jsonPath("$.items").isEmpty());

        // 4. Charge payment with matching amount -> Expect COMPLETED
        PaymentRequest paymentRequest = buildCardPayment(totalAmount, "Guest Tester", VALID_TEST_CARD, futureExpiry());
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(paymentRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.transactionId").isString());

        // 5. Verify order status advanced to CONFIRMED
        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    @DisplayName("Reject CREDIT_CARD payment without required card fields with 400 Bad Request")
    void shouldRejectCreditCardPaymentWithoutCardDetailsWith400() throws Exception {
        Long productId = resolveProductWithMinimumStock(1);
        JsonNode checkoutNode = checkoutGuestOrder(productId, 1, "Missing Card Tester", "missingcard@example.com", "Rothschild 10, Tel Aviv");

        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        PaymentRequest incompleteCardRequest = PaymentRequest.builder()
                .paymentMethod(PaymentMethod.CREDIT_CARD)
                .amount(totalAmount)
                .build();

        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(incompleteCardRequest)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Reject card payment with expired expiryDate with 400 Bad Request")
    void shouldRejectExpiredCreditCardWith400() throws Exception {
        Long productId = resolveProductWithMinimumStock(1);
        JsonNode checkoutNode = checkoutGuestOrder(productId, 1, "Expired Card Tester", "expired@example.com", "Rothschild 20, Tel Aviv");

        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        String expiredDate = YearMonth.now().minusMonths(1).format(EXPIRY_FORMATTER);
        PaymentRequest expiredCardRequest = buildCardPayment(totalAmount, "Expired Card Tester", VALID_TEST_CARD, expiredDate);

        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(expiredCardRequest)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Enforce State Machine Transitions and Guard Terminal States")
    void shouldEnforceOrderLifecycleStateMachineTransitions() throws Exception {
        String adminToken = obtainAdminToken();
        Long productId = resolveProductWithMinimumStock(1);

        // 1. Checkout order -> PENDING
        JsonNode checkoutNode = checkoutGuestOrder(productId, 1, "Lifecycle Tester", "sm@example.com", "Herzl St 10, Haifa");
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        // 2. Illegal transition: Cannot jump directly from PENDING to SHIPPED -> Expect 409 Conflict
        UpdateOrderStatusRequest illegalJump = new UpdateOrderStatusRequest(OrderStatus.SHIPPED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(illegalJump)))
                .andExpect(status().isConflict());

        // 3. Business rule guard: Cannot confirm an unpaid PENDING order -> Expect 422
        UpdateOrderStatusRequest unpaidConfirm = new UpdateOrderStatusRequest(OrderStatus.CONFIRMED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(unpaidConfirm)))
                .andExpect(status().is(422));

        // 4. Complete payment -> Order automatically transitions to CONFIRMED
        PaymentRequest paymentRequest = buildCardPayment(totalAmount, "Lifecycle Tester", VALID_TEST_CARD, futureExpiry());
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(paymentRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        // 5. Legal transition: CONFIRMED -> SHIPPED
        UpdateOrderStatusRequest shipRequest = new UpdateOrderStatusRequest(OrderStatus.SHIPPED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(shipRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SHIPPED"));

        // 6. Legal transition: SHIPPED -> DELIVERED (Terminal)
        UpdateOrderStatusRequest deliverRequest = new UpdateOrderStatusRequest(OrderStatus.DELIVERED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(deliverRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"));

        // 7. Terminal state guard: Cannot modify an order already in DELIVERED status -> Expect 409 Conflict
        UpdateOrderStatusRequest modifyDelivered = new UpdateOrderStatusRequest(OrderStatus.CANCELLED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modifyDelivered)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("Admin Cancellation Restores Product Stock Accurately")
    void shouldRestoreProductStockWhenAdminCancelsOrder() throws Exception {
        String adminToken = obtainAdminToken();
        Long productId = resolveProductWithMinimumStock(3);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        // 1. Checkout 3 units
        JsonNode checkoutNode = checkoutGuestOrder(productId, 3, "Cancel Tester", "cancel@example.com", "Dizengoff 100, Tel Aviv");
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();

        // Verify stock decreased by 3
        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock - 3);

        // 2. Admin cancels order -> Expect CANCELLED and stock restored
        UpdateOrderStatusRequest cancelRequest = new UpdateOrderStatusRequest(OrderStatus.CANCELLED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cancelRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        // 3. Verify stock restored back to initial level
        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock);
    }

    @Test
    @DisplayName("Payment Decline Leaves Order Pending and Preserves Stock Reservation")
    void shouldLeaveOrderPendingAndPreserveStockWhenPaymentDeclines() throws Exception {
        Long productId = resolveProductWithMinimumStock(2);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        // 1. Checkout 2 units
        JsonNode checkoutNode = checkoutGuestOrder(productId, 2, "Decline Tester", "decline@example.com", "Rabin Sq 1, Tel Aviv");
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        // Verify stock decreased by 2
        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock - 2);

        // 2. Charge using card ending in 0000 -> Simulates payment decline
        PaymentRequest declinedPayment = buildCardPayment(totalAmount, "Decline Tester", DECLINED_TEST_CARD, futureExpiry());
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(declinedPayment)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));

        // 3. Verify order status remains PENDING so customer can retry with another card
        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));

        // 4. Verify stock remains reserved for the pending order
        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock - 2);
    }

    @Test
    @DisplayName("Fifth consecutive payment decline cancels the PENDING order and restores stock")
    void shouldCancelOrderAndRestoreStockAfterFiveConsecutivePaymentDeclines() throws Exception {
        Long productId = resolveProductWithMinimumStock(2);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        // 1. Checkout 2 units
        JsonNode checkoutNode = checkoutGuestOrder(productId, 2, "Max Retry Tester", "maxretry@example.com", "Bialik 5, Ramat Gan");
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        PaymentRequest declinedPayment = buildCardPayment(totalAmount, "Max Retry Tester", DECLINED_TEST_CARD, futureExpiry());

        // 2. Fail 5 times
        for (int attempt = 1; attempt <= 5; attempt++) {
            mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(declinedPayment)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("FAILED"));
        }

        // 3. Order must now be CANCELLED and stock restored
        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock);
    }

    @Test
    @DisplayName("PendingOrderExpiryJob cancels PENDING orders older than 30 minutes and restores stock")
    void shouldCancelExpiredPendingOrderAndRestoreStock() throws Exception {
        pendingOrderExpiryJob.cancelExpiredPendingOrders();
        flushAndClear();

        Long productId = resolveProductWithMinimumStock(2);
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = checkoutGuestOrder(productId, 2, "Expiry Tester", "expiry@example.com", "Herzl 99, Tel Aviv");
        long orderId = checkoutNode.path(FIELD_ID).asLong();
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();

        // Backdate createdAt to 31 minutes ago
        entityManager.createQuery("UPDATE Order o SET o.createdAt = :expiredAt WHERE o.id = :id")
                .setParameter("expiredAt", LocalDateTime.now().minusMinutes(31))
                .setParameter("id", orderId)
                .executeUpdate();
        flushAndClear();

        pendingOrderExpiryJob.cancelExpiredPendingOrders();

        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock);
    }

    @Test
    @DisplayName("Cancelling a CONFIRMED paid order marks payment REFUNDED and restores stock")
    void shouldRefundPaymentAndRestoreStockWhenCancellingConfirmedOrder() throws Exception {
        String adminToken = obtainAdminToken();
        Long productId = resolveProductWithMinimumStock(1);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        // 1. Add item and checkout
        JsonNode checkoutNode = checkoutGuestOrder(productId, 1, "Paid Cancel Tester", "paidcancel@example.com", "Dizengoff 50, Tel Aviv");
        long orderId = checkoutNode.path(FIELD_ID).asLong();
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        // 2. Complete payment -> Order becomes CONFIRMED, Payment becomes COMPLETED
        PaymentRequest validPayment = buildCardPayment(totalAmount, "Paid Cancel Tester", VALID_TEST_CARD, futureExpiry());
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validPayment)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        // 3. Admin cancels the paid CONFIRMED order -> Payment becomes REFUNDED and stock is restored
        UpdateOrderStatusRequest cancelRequest = new UpdateOrderStatusRequest(OrderStatus.CANCELLED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cancelRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        flushAndClear();
        assertThat(paymentRepository.findByOrderId(orderId).orElseThrow().getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock);
    }

    @Test
    @DisplayName("GET /api/products/{id} reflects updated stock immediately after checkout without stale cache")
    void shouldEvictProductCacheOnCheckout() throws Exception {
        Long productId = resolveProductWithMinimumStock(2);

        // 1. Prime the products cache via GET /api/products/{id}
        MvcResult initialGet = mockMvc.perform(get(PRODUCTS_URL + productId))
                .andExpect(status().isOk())
                .andReturn();
        int initialStock = objectMapper.readTree(initialGet.getResponse().getContentAsString())
                .path("stockQuantity")
                .asInt();

        // 2. Add 2 units and checkout
        checkoutGuestOrder(productId, 2, "Cache Tester", "cache@example.com", "Allenby 10, Tel Aviv");

        // Simulate a separate HTTP request's persistence context while keeping Caffeine L2 cache intact
        flushAndClear();

        // 3. Immediately query GET /api/products/{id} again -> Must reflect decremented stock
        mockMvc.perform(get(PRODUCTS_URL + productId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockQuantity").value(initialStock - 2));
    }

    @Test
    @DisplayName("cancelIfPending skips already CONFIRMED paid order without refunding or restoring stock")
    void shouldSkipConfirmedOrderInCancelIfPending() throws Exception {
        Long productId = resolveProductWithMinimumStock(1);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = checkoutGuestOrder(productId, 1, "Skip Expiry Tester", "skipexpiry@example.com", "Allenby 20, Tel Aviv");
        long orderId = checkoutNode.path(FIELD_ID).asLong();
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        PaymentRequest validPayment = buildCardPayment(totalAmount, "Skip Expiry Tester", VALID_TEST_CARD, futureExpiry());
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validPayment)))
                .andExpect(status().isOk());

        boolean cancelled = orderService.cancelIfPending(trackingNumber);
        assertThat(cancelled).isFalse();

        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        flushAndClear();
        assertThat(paymentRepository.findByOrderId(orderId).orElseThrow().getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock - 1);
    }

    @Test
    @DisplayName("cancelIfPending cancels PENDING order and restores product stock")
    void shouldCancelPendingOrderAndRestoreStockInCancelIfPending() throws Exception {
        Long productId = resolveProductWithMinimumStock(2);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = checkoutGuestOrder(productId, 2, "Cancel Pending Tester", "cancelpending@example.com", "Allenby 30, Tel Aviv");
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();

        boolean cancelled = orderService.cancelIfPending(trackingNumber);
        assertThat(cancelled).isTrue();

        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock);
    }
}
