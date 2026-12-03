package com.ecommerce.api.commerce;

import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.event.OrderEventListener;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.concurrent.TimeUnit;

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
class OrderEventAsyncIntegrationTest {

    private static final String ORDERS_CHECKOUT_URL = "/api/orders/checkout";
    private static final String FIELD_TRACKING_NUMBER = "trackingNumber";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OrderEventListener orderEventListener;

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
        orderEventListener.reset(1);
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

        boolean completed = orderEventListener.getLatch().await(5, TimeUnit.SECONDS);
        assertThat(completed).isTrue();
        assertThat(orderEventListener.getProcessedEventCount()).isGreaterThanOrEqualTo(1);

        OrderPlacedEvent capturedEvent = orderEventListener.getLastProcessedEvent();
        assertThat(capturedEvent).isNotNull();
        assertThat(capturedEvent.trackingNumber()).isEqualTo(createdTrackingNumber);
        assertThat(capturedEvent.customerEmail()).isEqualTo("async.tester@example.com");
        assertThat(capturedEvent.customerName()).isEqualTo("Event Tester");

        String workerThread = orderEventListener.getExecutionThreadName();
        assertThat(workerThread).isNotNull();
        assertThat(workerThread).startsWith("order-event-");
    }
}
