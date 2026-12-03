package com.ecommerce.api.security;

import com.ecommerce.api.dto.request.ProductRequest;
import com.ecommerce.api.entity.Category;
import com.ecommerce.api.repository.CategoryRepository;
import com.ecommerce.api.util.IntegrationTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.List;

import static com.ecommerce.api.util.IntegrationTestSupport.BEARER_PREFIX;
import static com.ecommerce.api.util.IntegrationTestSupport.HEADER_AUTHORIZATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying public catalog access, category deletion constraints, and role-based access control (RBAC).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CatalogSecurityIntegrationTest {

    private static final String PRODUCTS_URL = "/api/products";
    private static final String CATEGORIES_URL = "/api/categories/";
    private static final String DEFAULT_TEST_PASSWORD = "Password@123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private IntegrationTestSupport testSupport;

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
        String customerToken = testSupport.registerCustomerAndGetToken(
                mockMvc, "Buyer", "User", "buyer.role@example.com", DEFAULT_TEST_PASSWORD
        );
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
        String adminToken = testSupport.obtainAdminToken(mockMvc);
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

    @Test
    @DisplayName("Deleting a category that still contains products returns 409 Conflict")
    void shouldReturn409ConflictWhenDeletingCategoryWithProducts() throws Exception {
        String adminToken = testSupport.obtainAdminToken(mockMvc);

        MvcResult result = mockMvc.perform(get(PRODUCTS_URL).param("size", "1"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode content = objectMapper.readTree(result.getResponse().getContentAsString()).path("content");
        assertThat(content.isArray() && !content.isEmpty()).isTrue();
        long categoryWithProductsId = content.get(0).path("categoryId").asLong();

        mockMvc.perform(delete(CATEGORIES_URL + categoryWithProductsId)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken))
                .andExpect(status().isConflict());
    }
}
