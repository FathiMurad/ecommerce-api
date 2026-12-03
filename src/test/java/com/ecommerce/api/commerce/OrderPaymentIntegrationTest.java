package com.ecommerce.api.commerce;

import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.dto.request.PaymentRequest;
import com.ecommerce.api.dto.request.UpdateOrderStatusRequest;
import com.ecommerce.api.entity.enums.OrderStatus;
import com.ecommerce.api.entity.enums.PaymentMethod;
import com.ecommerce.api.entity.enums.PaymentStatus;
import com.ecommerce.api.repository.PaymentRepository;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.scheduler.PendingOrderExpiryJob;
import com.ecommerce.api.service.OrderService;
import com.ecommerce.api.util.IntegrationTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static com.ecommerce.api.util.IntegrationTestSupport.BEARER_PREFIX;
import static com.ecommerce.api.util.IntegrationTestSupport.HEADER_AUTHORIZATION;
import static com.ecommerce.api.util.IntegrationTestSupport.HEADER_CART_TOKEN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end integration tests covering checkout, cart merging, payment lifecycle, stock reservation, expiry jobs, and caching.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class OrderPaymentIntegrationTest {

    private static final String PRODUCTS_URL = "/api/products/";
    private static final String CART_URL = "/api/cart";
    private static final String CART_ITEMS_URL = "/api/cart/items";
    private static final String ORDERS_URL = "/api/orders/";
    private static final String ORDERS_CHECKOUT_URL = "/api/orders/checkout";
    private static final String PAYMENTS_ORDERS_URL = "/api/payments/orders/";

    private static final String FIELD_ID = "id";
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

    @Autowired
    private IntegrationTestSupport testSupport;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String futureExpiry() {
        return YearMonth.now().plusYears(2).format(EXPIRY_FORMATTER);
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
        Long productId = testSupport.resolveProductWithMinimumStock(2);
        String cartToken = testSupport.createGuestCartWithItem(mockMvc, productId, 2);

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

        mockMvc.perform(get(CART_URL)
                        .header(HEADER_CART_TOKEN, cartToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(0))
                .andExpect(jsonPath("$.items").isEmpty());

        PaymentRequest paymentRequest = buildCardPayment(totalAmount, "Guest Tester", VALID_TEST_CARD, futureExpiry());
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(paymentRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.transactionId").isString());

        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    @DisplayName("Checkout merges guest cart items into existing user cart instead of dropping them")
    void shouldMergeGuestCartIntoUserCartOnCheckout() throws Exception {
        List<Long> productIds = testSupport.resolveAvailableProductIds(2);
        Long firstProductId = productIds.get(0);
        Long secondProductId = productIds.get(1);

        String userToken = testSupport.registerCustomerAndGetToken(
                mockMvc, "Merge", "Tester", "merge.checkout@example.com", "Password@123"
        );

        mockMvc.perform(post(CART_ITEMS_URL)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AddToCartRequest(firstProductId, 1))))
                .andExpect(status().isOk());

        String guestCartToken = testSupport.createGuestCartWithItem(mockMvc, secondProductId, 1);

        CheckoutRequest checkout = new CheckoutRequest("Merge Tester", "merge.checkout@example.com", "10 Main St");
        mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + userToken)
                        .header(HEADER_CART_TOKEN, guestCartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkout)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    @DisplayName("Reject CREDIT_CARD payment without required card fields with 400 Bad Request")
    void shouldRejectCreditCardPaymentWithoutCardDetailsWith400() throws Exception {
        Long productId = testSupport.resolveProductWithMinimumStock(1);
        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 1, "Missing Card Tester", "missingcard@example.com", "Rothschild 10, Tel Aviv"
        );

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
        Long productId = testSupport.resolveProductWithMinimumStock(1);
        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 1, "Expired Card Tester", "expired@example.com", "Rothschild 20, Tel Aviv"
        );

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
    @DisplayName("Mismatched payment amount returns 422 Unprocessable Content")
    void shouldReturn422WhenPaymentAmountMismatchesOrderTotal() throws Exception {
        Long productId = testSupport.resolveProductWithMinimumStock(1);
        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 1, "Mismatch Tester", "mismatch@example.com", "30 Main St"
        );
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();

        PaymentRequest wrongAmountRequest = buildCardPayment(
                new BigDecimal("999.99"), "Mismatch Tester", VALID_TEST_CARD, futureExpiry()
        );

        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(wrongAmountRequest)))
                .andExpect(status().is(422));
    }

    @Test
    @DisplayName("Enforce State Machine Transitions and Guard Terminal States")
    void shouldEnforceOrderLifecycleStateMachineTransitions() throws Exception {
        String adminToken = testSupport.obtainAdminToken(mockMvc);
        Long productId = testSupport.resolveProductWithMinimumStock(1);

        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 1, "Lifecycle Tester", "sm@example.com", "Herzl St 10, Haifa"
        );
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        UpdateOrderStatusRequest illegalJump = new UpdateOrderStatusRequest(OrderStatus.SHIPPED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(illegalJump)))
                .andExpect(status().isConflict());

        UpdateOrderStatusRequest unpaidConfirm = new UpdateOrderStatusRequest(OrderStatus.CONFIRMED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(unpaidConfirm)))
                .andExpect(status().is(422));

        PaymentRequest paymentRequest = buildCardPayment(totalAmount, "Lifecycle Tester", VALID_TEST_CARD, futureExpiry());
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(paymentRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        UpdateOrderStatusRequest shipRequest = new UpdateOrderStatusRequest(OrderStatus.SHIPPED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(shipRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SHIPPED"));

        UpdateOrderStatusRequest deliverRequest = new UpdateOrderStatusRequest(OrderStatus.DELIVERED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(deliverRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"));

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
        String adminToken = testSupport.obtainAdminToken(mockMvc);
        Long productId = testSupport.resolveProductWithMinimumStock(3);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 3, "Cancel Tester", "cancel@example.com", "Dizengoff 100, Tel Aviv"
        );
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();

        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock - 3);

        UpdateOrderStatusRequest cancelRequest = new UpdateOrderStatusRequest(OrderStatus.CANCELLED);
        mockMvc.perform(patch(ORDERS_URL + trackingNumber + "/status")
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cancelRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock);
    }

    @Test
    @DisplayName("Payment Decline Leaves Order Pending and Preserves Stock Reservation")
    void shouldLeaveOrderPendingAndPreserveStockWhenPaymentDeclines() throws Exception {
        Long productId = testSupport.resolveProductWithMinimumStock(2);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 2, "Decline Tester", "decline@example.com", "Rabin Sq 1, Tel Aviv"
        );
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock - 2);

        PaymentRequest declinedPayment = buildCardPayment(totalAmount, "Decline Tester", DECLINED_TEST_CARD, futureExpiry());
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(declinedPayment)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));

        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));

        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock - 2);
    }

    @Test
    @DisplayName("Fifth consecutive payment decline cancels the PENDING order, restores stock, and blocks sixth attempt with 409")
    void shouldCancelOrderAndRestoreStockAfterFiveConsecutivePaymentDeclines() throws Exception {
        Long productId = testSupport.resolveProductWithMinimumStock(2);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 2, "Max Retry Tester", "maxretry@example.com", "Bialik 5, Ramat Gan"
        );
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        PaymentRequest declinedPayment = buildCardPayment(totalAmount, "Max Retry Tester", DECLINED_TEST_CARD, futureExpiry());

        for (int attempt = 1; attempt <= 5; attempt++) {
            mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(declinedPayment)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("FAILED"));
        }

        mockMvc.perform(get(ORDERS_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        // 6th attempt on cancelled order must be rejected with 409 Conflict
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(declinedPayment)))
                .andExpect(status().isConflict());

        flushAndClear();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(initialStock);
    }

    @Test
    @DisplayName("PendingOrderExpiryJob cancels PENDING orders older than 30 minutes and restores stock")
    void shouldCancelExpiredPendingOrderAndRestoreStock() throws Exception {
        pendingOrderExpiryJob.cancelExpiredPendingOrders();
        flushAndClear();

        Long productId = testSupport.resolveProductWithMinimumStock(2);
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 2, "Expiry Tester", "expiry@example.com", "Herzl 99, Tel Aviv"
        );
        long orderId = checkoutNode.path(FIELD_ID).asLong();
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();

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
        String adminToken = testSupport.obtainAdminToken(mockMvc);
        Long productId = testSupport.resolveProductWithMinimumStock(1);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 1, "Paid Cancel Tester", "paidcancel@example.com", "Dizengoff 50, Tel Aviv"
        );
        long orderId = checkoutNode.path(FIELD_ID).asLong();
        String trackingNumber = checkoutNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(checkoutNode.path(FIELD_TOTAL_AMOUNT).asText());

        PaymentRequest validPayment = buildCardPayment(totalAmount, "Paid Cancel Tester", VALID_TEST_CARD, futureExpiry());
        mockMvc.perform(post(PAYMENTS_ORDERS_URL + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validPayment)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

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
        Long productId = testSupport.resolveProductWithMinimumStock(2);

        MvcResult initialGet = mockMvc.perform(get(PRODUCTS_URL + productId))
                .andExpect(status().isOk())
                .andReturn();
        int initialStock = objectMapper.readTree(initialGet.getResponse().getContentAsString())
                .path("stockQuantity")
                .asInt();

        testSupport.checkoutGuestOrder(mockMvc, productId, 2, "Cache Tester", "cache@example.com", "Allenby 10, Tel Aviv");

        flushAndClear();

        mockMvc.perform(get(PRODUCTS_URL + productId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockQuantity").value(initialStock - 2));
    }

    @Test
    @DisplayName("cancelIfPending skips already CONFIRMED paid order without refunding or restoring stock")
    void shouldSkipConfirmedOrderInCancelIfPending() throws Exception {
        Long productId = testSupport.resolveProductWithMinimumStock(1);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 1, "Skip Expiry Tester", "skipexpiry@example.com", "Allenby 20, Tel Aviv"
        );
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
        Long productId = testSupport.resolveProductWithMinimumStock(2);

        flushAndClear();
        int initialStock = productRepository.findById(productId).orElseThrow().getStockQuantity();

        JsonNode checkoutNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 2, "Cancel Pending Tester", "cancelpending@example.com", "Allenby 30, Tel Aviv"
        );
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
