package com.ecommerce.api.controller;

import com.ecommerce.api.dto.request.LoginRequest;
import com.ecommerce.api.dto.request.ProductRequest;
import com.ecommerce.api.dto.request.RegisterRequest;
import com.ecommerce.api.entity.Category;
import com.ecommerce.api.repository.CategoryRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying public catalog access and role-based access control (RBAC) for product management.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CatalogSecurityIntegrationTest {

    private static final String PRODUCTS_URL = "/api/products";
    private static final String AUTH_REGISTER_URL = "/api/auth/register";
    private static final String AUTH_LOGIN_URL = "/api/auth/login";

    private static final String HEADER_AUTHORIZATION = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private static final String FIELD_TOKEN = "token";
    private static final String DEFAULT_TEST_PASSWORD = "Password@123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CategoryRepository categoryRepository;

    @Value("${app.init.admin.email}")
    private String adminEmail;

    @Value("${app.init.admin.password}")
    private String adminPassword;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private Long resolveExistingCategoryId() {
        return categoryRepository.findAll().stream()
                .findFirst()
                .map(Category::getId)
                .orElseThrow(() -> new IllegalStateException("No categories seeded in test database"));
    }

    private ProductRequest buildProductRequest(String name, String description, BigDecimal price, int stock, Long categoryId, List<String> imageUrls) {
        return ProductRequest.builder()
                .name(name)
                .description(description)
                .price(price)
                .stockQuantity(stock)
                .categoryId(categoryId)
                .imageUrls(imageUrls)
                .build();
    }

    private String registerCustomerAndGetToken() throws Exception {
        RegisterRequest register = RegisterRequest.builder()
                .firstName("Buyer")
                .lastName("User")
                .email("buyer.role@example.com")
                .password(DEFAULT_TEST_PASSWORD)
                .build();

        MvcResult regResult = mockMvc.perform(post(AUTH_REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(register)))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(regResult.getResponse().getContentAsString())
                .path(FIELD_TOKEN)
                .asText();
    }

    private String obtainAdminToken() throws Exception {
        LoginRequest adminLogin = LoginRequest.builder()
                .email(adminEmail)
                .password(adminPassword)
                .build();

        MvcResult loginResult = mockMvc.perform(post(AUTH_LOGIN_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(adminLogin)))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(loginResult.getResponse().getContentAsString())
                .path(FIELD_TOKEN)
                .asText();
    }

    @Test
    @DisplayName("Public catalog browsing: GET /api/products allows unauthenticated access")
    void shouldAllowPublicCatalogAccess() throws Exception {
        mockMvc.perform(get(PRODUCTS_URL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray());
    }

    @Test
    @DisplayName("RBAC: POST /api/products rejects unauthenticated requests with 401 Unauthorized")
    void shouldRejectUnauthenticatedProductCreationWith401() throws Exception {
        Long categoryId = resolveExistingCategoryId();
        ProductRequest productRequest = buildProductRequest(
                "Unauthorized Item",
                "Should be rejected",
                new BigDecimal("99.99"),
                10,
                categoryId,
                List.of()
        );

        mockMvc.perform(post(PRODUCTS_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(productRequest)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.timestamp").isString());
    }

    @Test
    @DisplayName("RBAC: POST /api/products rejects regular CUSTOMER role with 403 Forbidden")
    void shouldRejectCustomerProductCreationWith403() throws Exception {
        String customerToken = registerCustomerAndGetToken();
        Long categoryId = resolveExistingCategoryId();

        ProductRequest productRequest = buildProductRequest(
                "Hacker Product",
                "Should be rejected by role checker",
                new BigDecimal("10.00"),
                5,
                categoryId,
                List.of()
        );

        mockMvc.perform(post(PRODUCTS_URL)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(productRequest)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.timestamp").isString());
    }

    @Test
    @DisplayName("RBAC: POST /api/products succeeds when executed by ADMIN role")
    void shouldCreateProductWhenAuthenticatedAsAdmin() throws Exception {
        String adminToken = obtainAdminToken();
        Long categoryId = resolveExistingCategoryId();

        ProductRequest productRequest = buildProductRequest(
                "Admin Managed Mouse",
                "Ergonomic wireless mouse",
                new BigDecimal("49.99"),
                25,
                categoryId,
                List.of("https://images.unsplash.com/photo-1527864550417-7fd91fc51a46")
        );

        mockMvc.perform(post(PRODUCTS_URL)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(productRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Admin Managed Mouse"))
                .andExpect(jsonPath("$.price").value(49.99));
    }
}
