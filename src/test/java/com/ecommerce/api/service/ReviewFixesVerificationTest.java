package com.ecommerce.api.service;

import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.dto.request.LoginRequest;
import com.ecommerce.api.dto.request.PaymentRequest;
import com.ecommerce.api.dto.request.RegisterRequest;
import com.ecommerce.api.dto.request.UpdateOrderStatusRequest;
import com.ecommerce.api.entity.enums.OrderStatus;
import com.ecommerce.api.entity.enums.PaymentMethod;
import com.ecommerce.api.util.PageRequests;
import com.ecommerce.api.util.SortFields;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end integration tests verifying cart merging, payment retry limits, state transitions, and sort whitelists.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ReviewFixesVerificationTest {

    @Autowired
    private MockMvc mockMvc;

    @Value("${app.init.admin.email}")
    private String adminEmail;

    @Value("${app.init.admin.password}")
    private String adminPassword;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String obtainAdminToken() throws Exception {
        LoginRequest loginRequest = LoginRequest.builder()
                .email(adminEmail)
                .password(adminPassword)
                .build();

        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    private List<Long> getAvailableProductIds(int count) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/products")
                        .param("size", String.valueOf(Math.max(count, 10))))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode content = objectMapper.readTree(result.getResponse().getContentAsString()).get("content");
        List<Long> ids = new ArrayList<>();
        for (JsonNode product : content) {
            if (product.get("stockQuantity").asInt() >= 2) {
                ids.add(product.get("id").asLong());
                if (ids.size() == count) {
                    break;
                }
            }
        }
        assertThat(ids).hasSize(count);
        return ids;
    }

    private Long findCategoryIdWithProducts() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/products")
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode content = objectMapper.readTree(result.getResponse().getContentAsString()).get("content");
        assertThat(content.isArray() && !content.isEmpty()).isTrue();
        return content.get(0).get("categoryId").asLong();
    }

    private JsonNode createGuestOrder(Long productId, String name, String email, String address) throws Exception {
        MvcResult cartRes = mockMvc.perform(post("/api/cart/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AddToCartRequest(productId, 1))))
                .andExpect(status().isOk())
                .andReturn();
        String cartToken = objectMapper.readTree(cartRes.getResponse().getContentAsString()).get("cartToken").asText();

        CheckoutRequest checkout = new CheckoutRequest(name, email, address);
        MvcResult orderRes = mockMvc.perform(post("/api/orders/checkout")
                        .header("X-Cart-Token", cartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkout)))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(orderRes.getResponse().getContentAsString());
    }

    @Test
    @DisplayName("Checkout merges guest cart items into existing user cart instead of dropping them")
    void shouldMergeGuestCartIntoUserCartOnCheckout() throws Exception {
        List<Long> productIds = getAvailableProductIds(2);
        Long firstProductId = productIds.get(0);
        Long secondProductId = productIds.get(1);

        RegisterRequest register = RegisterRequest.builder()
                .firstName("Merge")
                .lastName("Tester")
                .email("merge.checkout@example.com")
                .password("Password@123")
                .build();

        MvcResult regRes = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(register)))
                .andExpect(status().isCreated())
                .andReturn();
        String userToken = objectMapper.readTree(regRes.getResponse().getContentAsString()).get("token").asText();

        // 1. User adds first product to their authenticated cart
        mockMvc.perform(post("/api/cart/items")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AddToCartRequest(firstProductId, 1))))
                .andExpect(status().isOk());

        // 2. Guest adds second product to an anonymous cart
        MvcResult guestCartRes = mockMvc.perform(post("/api/cart/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AddToCartRequest(secondProductId, 2))))
                .andExpect(status().isOk())
                .andReturn();
        String guestCartToken = objectMapper.readTree(guestCartRes.getResponse().getContentAsString())
                .get("cartToken")
                .asText();

        // 3. Authenticated user checks out passing X-Cart-Token -> Both products must be in the order!
        CheckoutRequest checkout = new CheckoutRequest("Merge Tester", "merge.checkout@example.com", "10 Main St");
        mockMvc.perform(post("/api/orders/checkout")
                        .header("Authorization", "Bearer " + userToken)
                        .header("X-Cart-Token", guestCartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkout)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    @DisplayName("Declined payment leaves order PENDING for first 4 attempts, cancels on 5th, and blocks 6th with 409 Conflict")
    void shouldKeepOrderPendingOnDeclineAndBlockAfterFiveAttempts() throws Exception {
        Long productId = getAvailableProductIds(1).get(0);
        JsonNode orderNode = createGuestOrder(productId, "Retry Tester", "retry@example.com", "20 Main St");
        String trackingNumber = orderNode.get("trackingNumber").asText();
        BigDecimal amount = new BigDecimal(orderNode.get("totalAmount").asText());

        PaymentRequest declinedRequest = PaymentRequest.builder()
                .paymentMethod(PaymentMethod.CREDIT_CARD)
                .amount(amount)
                .cardNumber("4580000000000000")
                .cardHolderName("Retry Tester")
                .expiryDate("12/28")
                .cvv("123")
                .build();

        // Attempts 1..4 return 200 with FAILED payment status, order stays PENDING
        for (int attempt = 1; attempt <= 4; attempt++) {
            mockMvc.perform(post("/api/payments/orders/" + trackingNumber)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(declinedRequest)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("FAILED"));

            mockMvc.perform(get("/api/orders/" + trackingNumber))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PENDING"));
        }

        // 5th attempt returns 200 with FAILED payment status and automatically cancels the order
        mockMvc.perform(post("/api/payments/orders/" + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(declinedRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));

        mockMvc.perform(get("/api/orders/" + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        // 6th attempt must be rejected with 409 Conflict
        mockMvc.perform(post("/api/payments/orders/" + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(declinedRequest)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("Mismatched payment amount returns 422 Unprocessable Content")
    void shouldReturn422WhenPaymentAmountMismatchesOrderTotal() throws Exception {
        Long productId = getAvailableProductIds(1).get(0);
        JsonNode orderNode = createGuestOrder(productId, "Mismatch Tester", "mismatch@example.com", "30 Main St");
        String trackingNumber = orderNode.get("trackingNumber").asText();

        PaymentRequest wrongAmountRequest = PaymentRequest.builder()
                .paymentMethod(PaymentMethod.CREDIT_CARD)
                .amount(new BigDecimal("999.99"))
                .cardNumber("4111111111111111")
                .cardHolderName("Mismatch Tester")
                .expiryDate("12/28")
                .cvv("123")
                .build();

        mockMvc.perform(post("/api/payments/orders/" + trackingNumber)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(wrongAmountRequest)))
                .andExpect(status().is(422));
    }

    @Test
    @DisplayName("Deleting a category that still contains products returns 409 Conflict")
    void shouldReturn409ConflictWhenDeletingCategoryWithProducts() throws Exception {
        String adminToken = obtainAdminToken();
        Long categoryWithProductsId = findCategoryIdWithProducts();

        mockMvc.perform(delete("/api/categories/" + categoryWithProductsId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("Skipping required order state transitions returns 409 Conflict")
    void shouldReturn409ConflictForInvalidOrderStateTransition() throws Exception {
        String adminToken = obtainAdminToken();
        Long productId = getAvailableProductIds(1).get(0);
        JsonNode orderNode = createGuestOrder(productId, "State Tester", "state@example.com", "40 Main St");
        String trackingNumber = orderNode.get("trackingNumber").asText();

        mockMvc.perform(patch("/api/orders/" + trackingNumber + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateOrderStatusRequest(OrderStatus.SHIPPED))))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("Order sort whitelist allows createdAt sorting")
    void shouldAllowCreatedAtInOrderSortWhitelist() {
        Pageable requested = PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt"));
        Pageable safe = PageRequests.safe(requested, SortFields.ORDER_SORT_FIELDS, "id");
        assertThat(safe.getSort().getOrderFor("createdAt")).isNotNull();
    }
}
