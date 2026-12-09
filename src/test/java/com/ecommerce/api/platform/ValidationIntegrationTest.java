package com.ecommerce.api.platform;

import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.dto.request.ProductRequest;
import com.ecommerce.api.dto.request.RegisterRequest;
import com.ecommerce.api.util.IntegrationTestSupport;
import com.ecommerce.api.util.PageRequestUtils;
import com.ecommerce.api.util.SortFields;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static com.ecommerce.api.util.IntegrationTestSupport.BEARER_PREFIX;
import static com.ecommerce.api.util.IntegrationTestSupport.HEADER_AUTHORIZATION;
import static com.ecommerce.api.util.IntegrationTestSupport.HEADER_CART_TOKEN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying Bean Validation, malformed JSON handling, and pagination parameter sanitization.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ValidationIntegrationTest {

    private static final String AUTH_REGISTER_URL = "/api/auth/register";
    private static final String CART_ITEMS_URL = "/api/cart/items";
    private static final String PRODUCTS_URL = "/api/products";
    private static final String ORDERS_CHECKOUT_URL = "/api/orders/checkout";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private IntegrationTestSupport testSupport;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private RequestPostProcessor remoteIp(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    @Test
    @DisplayName("Should reject invalid checkout request with 400 and validation errors")
    void shouldRejectInvalidCheckoutRequestWith400AndValidationErrors() throws Exception {
        CheckoutRequest invalidCheckout = new CheckoutRequest("", "not-an-email", "");

        mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidCheckout))
                        .with(remoteIp("192.168.200.1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.validationErrors.customerName").isNotEmpty())
                .andExpect(jsonPath("$.validationErrors.customerEmail").isNotEmpty())
                .andExpect(jsonPath("$.validationErrors.shippingAddress").isNotEmpty());
    }

    @Test
    @DisplayName("Should reject invalid register request with 400 and field-level validation errors")
    void shouldRejectInvalidRegisterRequestWith400AndValidationErrors() throws Exception {
        RegisterRequest invalidRegister = RegisterRequest.builder()
                .firstName("")
                .lastName("")
                .email("invalid-email-address")
                .password("Pass123")
                .build();

        mockMvc.perform(post(AUTH_REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRegister)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.validationErrors.firstName").isNotEmpty())
                .andExpect(jsonPath("$.validationErrors.lastName").isNotEmpty())
                .andExpect(jsonPath("$.validationErrors.email").isNotEmpty())
                .andExpect(jsonPath("$.validationErrors.password").isNotEmpty());
    }

    @Test
    @DisplayName("Should reject invalid cart addition with 400 when quantity is zero or product id is null")
    void shouldRejectInvalidAddToCartRequestWith400() throws Exception {
        String invalidPayload = """
                {
                  "productId": null,
                  "quantity": 0
                }
                """;

        mockMvc.perform(post(CART_ITEMS_URL)
                        .header(HEADER_CART_TOKEN, "cart-validation-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.validationErrors.productId").isNotEmpty())
                .andExpect(jsonPath("$.validationErrors.quantity").isNotEmpty());
    }

    @Test
    @DisplayName("Should reject product creation with negative price and missing fields")
    void shouldRejectInvalidProductCreationWith400() throws Exception {
        String adminToken = testSupport.obtainAdminToken(mockMvc);

        ProductRequest invalidProduct = ProductRequest.builder()
                .name("")
                .price(new BigDecimal("-15.00"))
                .stockQuantity(-1)
                .categoryId(null)
                .build();

        mockMvc.perform(post(PRODUCTS_URL)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidProduct)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.validationErrors.name").isNotEmpty())
                .andExpect(jsonPath("$.validationErrors.price").isNotEmpty())
                .andExpect(jsonPath("$.validationErrors.stockQuantity").isNotEmpty())
                .andExpect(jsonPath("$.validationErrors.categoryId").isNotEmpty());
    }

    @Test
    @DisplayName("Should return 400 Bad Request for malformed JSON request bodies")
    void shouldReturn400WhenJsonPayloadIsMalformed() throws Exception {
        String malformedJson = "{\"customerName\": \"Test\", \"customerEmail\": ";

        mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(malformedJson)
                        .with(remoteIp("192.168.200.2")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Malformed JSON request body or invalid field format."));
    }

    @Test
    @DisplayName("Should safely handle pagination abuse and malicious sort parameters without throwing 500")
    void shouldSafelySanitizePaginationAndSortEdgeCases() throws Exception {
        mockMvc.perform(get(PRODUCTS_URL)
                        .param("page", "-10")
                        .param("size", "99999")
                        .param("sortBy", "nonExistentField;DROP TABLE products")
                        .param("sortDirection", "invalidDirection"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pageNumber").value(0))
                .andExpect(jsonPath("$.content").isArray());
    }

    @Test
    @DisplayName("Order sort whitelist allows createdAt sorting")
    void shouldAllowCreatedAtInOrderSortWhitelist() {
        Pageable requested = PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt"));
        Pageable safe = PageRequestUtils.safe(requested, SortFields.ORDER_SORT_FIELDS, "id");
        assertThat(safe.getSort().getOrderFor("createdAt")).isNotNull();
    }
}
