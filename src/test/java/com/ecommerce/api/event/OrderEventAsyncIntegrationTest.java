package com.ecommerce.api.event;

import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.repository.OrderRepository;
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

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying transactional event publication and asynchronous listener execution.
 */
@SpringBootTest
@AutoConfigureMockMvc
class OrderEventAsyncIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OrderEventListener orderEventListener;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ProductRepository productRepository;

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
            try {
                orderRepository.delete(orderRepository.getByTrackingNumberOrThrow(createdTrackingNumber));
            } catch (com.ecommerce.api.exception.ResourceNotFoundException ignored) {
            }
        }
        if (usedProductId != null) {
            productRepository.findById(usedProductId).ifPresent(product -> {
                product.setStockQuantity(product.getStockQuantity() + 1);
                productRepository.save(product);
            });
        }
    }

    private Long findAvailableProductId() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/products")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode content = objectMapper.readTree(result.getResponse().getContentAsString()).get("content");
        for (JsonNode product : content) {
            if (product.get("stockQuantity").asInt() >= 1) {
                return product.get("id").asLong();
            }
        }
        throw new IllegalStateException("No product with available stock found in test database");
    }

    @Test
    @DisplayName("Should dispatch OrderPlacedEvent after transaction commit and process on dedicated thread pool")
    void shouldDispatchAndProcessOrderPlacedEventAsynchronously() throws Exception {
        usedProductId = findAvailableProductId();

        // 1. Add available product to guest cart
        AddToCartRequest addRequest = new AddToCartRequest(usedProductId, 1);
        MvcResult addResult = mockMvc.perform(post("/api/cart/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(addRequest)))
                .andExpect(status().isOk())
                .andReturn();

        String cartToken = objectMapper.readTree(addResult.getResponse().getContentAsString())
                .get("cartToken")
                .asText();

        // 2. Execute Checkout -> Triggers commit and OrderPlacedEvent publication
        CheckoutRequest checkoutRequest = new CheckoutRequest(
                "Event Tester",
                "async.tester@example.com",
                "Rabin St 12, Haifa"
        );
        MvcResult checkoutResult = mockMvc.perform(post("/api/orders/checkout")
                        .header("X-Cart-Token", cartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkoutRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.trackingNumber").isString())
                .andReturn();

        JsonNode checkoutNode = objectMapper.readTree(checkoutResult.getResponse().getContentAsString());
        createdTrackingNumber = checkoutNode.get("trackingNumber").asText();

        // 3. Await asynchronous event listener execution deterministically without busy-waiting
        boolean completed = orderEventListener.getLatch().await(5, TimeUnit.SECONDS);
        assertThat(completed).isTrue();

        // 4. Assert event handled successfully
        assertThat(orderEventListener.getProcessedEventCount()).isGreaterThanOrEqualTo(1);

        OrderPlacedEvent capturedEvent = orderEventListener.getLastProcessedEvent();
        assertThat(capturedEvent).isNotNull();
        assertThat(capturedEvent.trackingNumber()).isEqualTo(createdTrackingNumber);
        assertThat(capturedEvent.customerEmail()).isEqualTo("async.tester@example.com");
        assertThat(capturedEvent.customerName()).isEqualTo("Event Tester");

        // 5. Assert execution thread belonged to dedicated thread pool prefix
        String workerThread = orderEventListener.getExecutionThreadName();
        assertThat(workerThread).isNotNull();
        assertThat(workerThread).startsWith("order-event-");
    }
}
