package com.ecommerce.api.util;

import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.dto.request.LoginRequest;
import com.ecommerce.api.dto.request.RegisterRequest;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.repository.ProductRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Shared helper component providing reusable setup and HTTP flows for integration tests.
 */
@Component
public class IntegrationTestSupport {

    public static final String HEADER_AUTHORIZATION = "Authorization";
    public static final String HEADER_CART_TOKEN = "X-Cart-Token";
    public static final String BEARER_PREFIX = "Bearer ";

    private static final String AUTH_LOGIN_URL = "/api/auth/login";
    private static final String AUTH_REGISTER_URL = "/api/auth/register";
    private static final String CART_ITEMS_URL = "/api/cart/items";
    private static final String ORDERS_CHECKOUT_URL = "/api/orders/checkout";

    private static final String FIELD_TOKEN = "token";
    private static final String FIELD_CART_TOKEN = "cartToken";

    private final ProductRepository productRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${app.init.admin.email}")
    private String adminEmail;

    @Value("${app.init.admin.password}")
    private String adminPassword;

    public IntegrationTestSupport(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    public Long resolveProductWithMinimumStock(int minStock) {
        return productRepository.findByStockQuantityGreaterThan(minStock - 1, PageRequest.of(0, 1))
                .stream()
                .findFirst()
                .map(Product::getId)
                .orElseThrow(() -> new IllegalStateException("No product found with stock >= " + minStock));
    }

    public List<Long> resolveAvailableProductIds(int count) {
        List<Long> ids = productRepository.findByStockQuantityGreaterThan(0, PageRequest.of(0, count)).stream()
                .map(Product::getId)
                .toList();
        assertThat(ids)
                .as("Expected at least %d products with available stock in test database", count)
                .hasSize(count);
        return ids;
    }

    public String obtainAdminToken(MockMvc mockMvc) throws Exception {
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

    public String registerCustomerAndGetToken(MockMvc mockMvc, String firstName, String lastName,
                                              String email, String password) throws Exception {
        RegisterRequest registerRequest = RegisterRequest.builder()
                .firstName(firstName)
                .lastName(lastName)
                .email(email)
                .password(password)
                .build();

        MvcResult result = mockMvc.perform(post(AUTH_REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path(FIELD_TOKEN)
                .asText();
    }

    public String createGuestCartWithItem(MockMvc mockMvc, Long productId, int quantity) throws Exception {
        return createGuestCartWithItem(mockMvc, productId, quantity, null);
    }

    public String createGuestCartWithItem(MockMvc mockMvc, Long productId, int quantity, String clientIp) throws Exception {
        AddToCartRequest addRequest = new AddToCartRequest(productId, quantity);
        var requestBuilder = post(CART_ITEMS_URL)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(addRequest));

        if (clientIp != null) {
            requestBuilder.with(req -> {
                req.setRemoteAddr(clientIp);
                return req;
            });
        }

        MvcResult result = mockMvc.perform(requestBuilder)
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path(FIELD_CART_TOKEN)
                .asText();
    }

    public JsonNode checkoutGuestOrder(MockMvc mockMvc, Long productId, int quantity,
                                       String customerName, String email, String address) throws Exception {
        String cartToken = createGuestCartWithItem(mockMvc, productId, quantity);
        CheckoutRequest checkoutRequest = new CheckoutRequest(customerName, email, address);

        MvcResult result = mockMvc.perform(post(ORDERS_CHECKOUT_URL)
                        .header(HEADER_CART_TOKEN, cartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(checkoutRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
