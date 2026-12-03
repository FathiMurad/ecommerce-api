package com.ecommerce.api.controller;

import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.dto.request.PaymentRequest;
import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.entity.enums.PaymentMethod;
import com.ecommerce.api.repository.CartRepository;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying Actuator health endpoints, Prometheus scraping, and custom Micrometer business metrics.
 */
@SpringBootTest(properties = {
        "management.endpoints.web.exposure.include=health,info,prometheus",
        "management.endpoint.prometheus.enabled=true",
        "management.prometheus.metrics.export.enabled=true"
})
@AutoConfigureMockMvc
class ObservabilityMetricsIntegrationTest {

    private static final String ACTUATOR_HEALTH_URL = "/actuator/health";
    private static final String ACTUATOR_PROMETHEUS_URL = "/actuator/prometheus";
    private static final String CART_ITEMS_URL = "/api/cart/items";
    private static final String ORDERS_CHECKOUT_URL = "/api/orders/checkout";
    private static final String PAYMENTS_ORDERS_URL = "/api/payments/orders/";

    private static final String HEADER_CART_TOKEN = "X-Cart-Token";

    private static final String FIELD_CART_TOKEN = "cartToken";
    private static final String FIELD_TRACKING_NUMBER = "trackingNumber";
    private static final String FIELD_TOTAL_AMOUNT = "totalAmount";

    private static final DateTimeFormatter EXPIRY_FORMATTER = DateTimeFormatter.ofPattern("MM/yy");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private CartRepository cartRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private Long usedProductId;
    private String createdCartToken;
    private String createdTrackingNumber;

    @BeforeEach
    void setUp() {
        usedProductId = null;
        createdCartToken = null;
        createdTrackingNumber = null;
    }

    @AfterEach
    void tearDown() {
        if (createdTrackingNumber != null) {
            Order order = orderRepository.getByTrackingNumberOrThrow(createdTrackingNumber);
            paymentRepository.findByOrderId(order.getId()).ifPresent(paymentRepository::delete);
            orderRepository.delete(order);
        }

        if (createdCartToken != null) {
            cartRepository.findByCartTokenWithItems(createdCartToken).ifPresent(cartRepository::delete);
        }

        if (usedProductId != null) {
            productRepository.findById(usedProductId).ifPresent(product -> {
                product.setStockQuantity(product.getStockQuantity() + 1);
                productRepository.save(product);
            });
        }
    }

    private Long resolveInStockProductId() {
        return productRepository.findByStockQuantityGreaterThan(0, PageRequest.of(0, 1))
                .stream()
                .findFirst()
                .map(Product::getId)
                .orElseThrow(() -> new IllegalStateException("No in-stock products available in test database"));
    }

    @Test
    @DisplayName("Actuator health endpoint should return UP status without sensitive details")
    void shouldReturnUpStatusFromHealthEndpoint() throws Exception {
        mockMvc.perform(get(ACTUATOR_HEALTH_URL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("Actuator Prometheus endpoint should expose metrics in Prometheus exposition format")
    void shouldExposeMetricsFromPrometheusEndpoint() throws Exception {
        MvcResult result = mockMvc.perform(get(ACTUATOR_PROMETHEUS_URL))
                .andExpect(status().isOk())
                .andReturn();

        String responseBody = result.getResponse().getContentAsString();
        assertThat(responseBody).contains("jvm_memory_used_bytes");
    }

    @Test
    @DisplayName("Executing checkout and payment should record business metrics in Prometheus registry")
    void shouldRecordBusinessMetricsAfterCheckoutAndPayment() throws Exception {
        // 1. Add item to guest cart
        usedProductId = resolveInStockProductId();
        AddToCartRequest addRequest = new AddToCartRequest(usedProductId, 1);
        MvcResult addResult = mockMvc.perform(post(CART_ITEMS_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(addRequest)))
                .andExpect(status().isOk())
                .andReturn();

        createdCartToken = objectMapper.readTree(addResult.getResponse().getContentAsString())
                .path(FIELD_CART_TOKEN)
                .asText();

        // 2. Perform Checkout -> commits transaction & triggers async OrderPlacedEvent (ecommerce_orders_total)
        CheckoutRequest checkoutRequest = new CheckoutRequest(
                "Metrics Buyer",
                "metrics@example.com",
                "Herzl St 50, Tel Aviv"
        );
        MvcResult checkoutResult = mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .header(HEADER_CART_TOKEN, createdCartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkoutRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode orderNode = objectMapper.readTree(checkoutResult.getResponse().getContentAsString());
        createdTrackingNumber = orderNode.path(FIELD_TRACKING_NUMBER).asText();
        BigDecimal totalAmount = new BigDecimal(orderNode.path(FIELD_TOTAL_AMOUNT).asText());

        // 3. Process Approved Payment -> triggers ecommerce_payments_processed_total & latency timer
        String validExpiry = YearMonth.now().plusYears(2).format(EXPIRY_FORMATTER);
        PaymentRequest paymentRequest = PaymentRequest.builder()
                .paymentMethod(PaymentMethod.CREDIT_CARD)
                .cardNumber("4111111111111111")
                .cardHolderName("Metrics Buyer")
                .expiryDate(validExpiry)
                .cvv("123")
                .amount(totalAmount)
                .build();

        mockMvc.perform(post(PAYMENTS_ORDERS_URL + createdTrackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(paymentRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        // 4. Verify Prometheus registry contains all custom business metrics (including async order metric)
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> {
                    MvcResult metricsResult = mockMvc.perform(get(ACTUATOR_PROMETHEUS_URL))
                            .andExpect(status().isOk())
                            .andReturn();

                    String prometheusOutput = metricsResult.getResponse().getContentAsString();
                    assertThat(prometheusOutput).contains("ecommerce_orders_total");
                    assertThat(prometheusOutput).contains("ecommerce_payments_processed_total");
                    assertThat(prometheusOutput).contains("ecommerce_payment_processing_time_seconds");
                });
    }
}
