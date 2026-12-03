package com.ecommerce.api.controller;

import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.dto.request.LoginRequest;
import com.ecommerce.api.dto.request.RegisterRequest;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.repository.ProductRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying account takeover prevention and isolation between guest orders and registered accounts.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class GuestOrderEmailSecurityIntegrationTest {

    private static final String CART_ITEMS_URL = "/api/cart/items";
    private static final String ORDERS_URL = "/api/orders";
    private static final String ORDERS_CHECKOUT_URL = "/api/orders/checkout";
    private static final String MY_ORDERS_URL = "/api/orders/my-orders";
    private static final String AUTH_REGISTER_URL = "/api/auth/register";
    private static final String AUTH_LOGIN_URL = "/api/auth/login";

    private static final String HEADER_CART_TOKEN = "X-Cart-Token";
    private static final String HEADER_AUTHORIZATION = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private static final String PARAM_CUSTOMER_EMAIL = "customerEmail";
    private static final String FIELD_CART_TOKEN = "cartToken";
    private static final String FIELD_TRACKING_NUMBER = "trackingNumber";
    private static final String FIELD_TOKEN = "token";

    private static final String DEFAULT_TEST_PASSWORD = "Password@123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ProductRepository productRepository;

    @Value("${app.init.admin.email}")
    private String adminEmail;

    @Value("${app.init.admin.password}")
    private String adminPassword;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private Long resolveInStockProductId() {
        return productRepository.findByStockQuantityGreaterThan(0, PageRequest.of(0, 1))
                .stream()
                .findFirst()
                .map(Product::getId)
                .orElseThrow(() -> new IllegalStateException("No in-stock products available in test database"));
    }

    private String placeGuestOrderAndGetTrackingNumber(String customerEmail) throws Exception {
        Long productId = resolveInStockProductId();
        AddToCartRequest addRequest = new AddToCartRequest(productId, 1);

        MvcResult addResult = mockMvc.perform(post(CART_ITEMS_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(addRequest)))
                .andExpect(status().isOk())
                .andReturn();

        String cartToken = objectMapper.readTree(addResult.getResponse().getContentAsString())
                .path(FIELD_CART_TOKEN)
                .asText();

        CheckoutRequest guestCheckout = new CheckoutRequest(
                "Guest Victim",
                customerEmail,
                "Secret Street 42, Tel Aviv"
        );

        MvcResult checkoutResult = mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .header(HEADER_CART_TOKEN, cartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(guestCheckout)))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(checkoutResult.getResponse().getContentAsString())
                .path(FIELD_TRACKING_NUMBER)
                .asText();
    }

    private String registerCustomerAndGetToken(String email) throws Exception {
        RegisterRequest registerRequest = RegisterRequest.builder()
                .firstName("Account")
                .lastName("Squatter")
                .email(email)
                .password(DEFAULT_TEST_PASSWORD)
                .build();

        MvcResult registerResult = mockMvc.perform(post(AUTH_REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(registerResult.getResponse().getContentAsString())
                .path(FIELD_TOKEN)
                .asText();
    }

    private String obtainAdminToken() throws Exception {
        LoginRequest adminLogin = LoginRequest.builder()
                .email(adminEmail)
                .password(adminPassword)
                .build();

        MvcResult adminLoginResult = mockMvc.perform(post(AUTH_LOGIN_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(adminLogin)))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(adminLoginResult.getResponse().getContentAsString())
                .path(FIELD_TOKEN)
                .asText();
    }

    @Test
    @DisplayName("Newly registered customer with same email as prior guest order cannot access it via email lookup")
    void shouldPreventNewlyRegisteredCustomerFromAccessingPriorGuestOrderViaEmail() throws Exception {
        String victimEmail = "victim-" + UUID.randomUUID() + "@example.com";

        // 1. Create a guest order with victimEmail
        String guestTrackingNumber = placeGuestOrderAndGetTrackingNumber(victimEmail);

        // 2. Register a new customer account using the exact same email address
        String customerToken = registerCustomerAndGetToken(victimEmail);

        // 3. Verify customer is blocked (403) from email-based order lookup
        mockMvc.perform(get(ORDERS_URL)
                        .param(PARAM_CUSTOMER_EMAIL, victimEmail)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + customerToken))
                .andExpect(status().isForbidden());

        // 4. Verify /my-orders does NOT include the unlinked guest order
        mockMvc.perform(get(MY_ORDERS_URL)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());

        // 5. Verify ROLE_ADMIN can still query orders by customer email
        String adminToken = obtainAdminToken();
        mockMvc.perform(get(ORDERS_URL)
                        .param(PARAM_CUSTOMER_EMAIL, victimEmail)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0]." + FIELD_TRACKING_NUMBER).value(guestTrackingNumber));
    }
}
