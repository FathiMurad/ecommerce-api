package com.ecommerce.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying OpenAPI specification generation, security requirements, and endpoint documentation.
 */
@SpringBootTest(properties = "springdoc.api-docs.enabled=true")
@AutoConfigureMockMvc
class OpenApiDocsIntegrationTest {

    private static final String API_DOCS_URL = "/v3/api-docs";
    private static final String PRODUCTS_PATH = "/api/products";
    private static final String CART_PATH = "/api/cart";
    private static final String CHECKOUT_PATH = "/api/orders/checkout";
    private static final String MY_ORDERS_PATH = "/api/orders/my-orders";
    private static final String ORDERS_PATH = "/api/orders";

    private static final String NODE_PATHS = "paths";
    private static final String NODE_SECURITY = "security";
    private static final String SECURITY_SCHEME_BEARER = "bearerAuth";
    private static final String ANONYMOUS_SECURITY_ENTRY = "{}";

    @Autowired
    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("GET /v3/api-docs returns valid OpenAPI JSON with accurate security metadata, license, and checkout docs")
    void shouldReturnValidOpenApiJsonWithAccurateSecurityMetadataAndDocs() throws Exception {
        MvcResult result = mockMvc.perform(get(API_DOCS_URL))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());

        assertThat(root.has("openapi")).isTrue();
        assertThat(root.path("info").path("license").path("name").asText()).isEqualTo("MIT License");

        // 1. Public catalog endpoint must NOT require bearerAuth
        JsonNode getProductsOp = root.path(NODE_PATHS).path(PRODUCTS_PATH).path("get");
        assertThat(getProductsOp.has(NODE_SECURITY)).isFalse();

        // 2. Guest-capable cart & checkout endpoints must allow unauthenticated access ({})
        JsonNode getCartSecurity = root.path(NODE_PATHS).path(CART_PATH).path("get").path(NODE_SECURITY);
        assertThat(getCartSecurity.isArray()).isTrue();
        assertThat(getCartSecurity.toString()).contains(ANONYMOUS_SECURITY_ENTRY);

        JsonNode checkoutOp = root.path(NODE_PATHS).path(CHECKOUT_PATH).path("post");
        assertThat(checkoutOp.path("description").asText())
                .contains("PENDING")
                .doesNotContain("confirmed order");

        // 3. Protected customer & admin endpoints must require bearerAuth without empty {}
        JsonNode myOrdersSecurity = root.path(NODE_PATHS).path(MY_ORDERS_PATH).path("get").path(NODE_SECURITY);
        assertThat(myOrdersSecurity.toString())
                .contains(SECURITY_SCHEME_BEARER)
                .doesNotContain(ANONYMOUS_SECURITY_ENTRY);

        JsonNode adminSearchSecurity = root.path(NODE_PATHS).path(ORDERS_PATH).path("get").path(NODE_SECURITY);
        assertThat(adminSearchSecurity.toString())
                .contains(SECURITY_SCHEME_BEARER)
                .doesNotContain(ANONYMOUS_SECURITY_ENTRY);
    }
}
