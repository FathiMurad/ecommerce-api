package com.ecommerce.api.controller;

import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.UpdateCartItemRequest;
import com.ecommerce.api.entity.Cart;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.repository.CartRepository;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.scheduler.GuestCartCleanupJob;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying anonymous cart persistence prevention, abandoned cart cleanup, and concurrent read safety.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class GuestCartLifecycleIntegrationTest {

    private static final String CART_URL = "/api/cart";
    private static final String CART_ITEMS_URL = "/api/cart/items";
    private static final String HEADER_CART_TOKEN = "X-Cart-Token";
    private static final String FIELD_CART_TOKEN = "cartToken";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CartRepository cartRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private GuestCartCleanupJob guestCartCleanupJob;

    @Autowired
    private EntityManager entityManager;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String nonTransactionalCartToken;

    @BeforeEach
    void setUp() {
        nonTransactionalCartToken = null;
    }

    @AfterEach
    void tearDown() {
        if (nonTransactionalCartToken != null) {
            cartRepository.findByCartTokenWithItems(nonTransactionalCartToken)
                    .ifPresent(cartRepository::delete);
        }
    }

    private Long resolveProductWithMinimumStock(int minStock) {
        return productRepository.findByStockQuantityGreaterThan(minStock - 1, PageRequest.of(0, 1))
                .stream()
                .findFirst()
                .map(Product::getId)
                .orElseThrow(() -> new IllegalStateException("No product found with stock >= " + minStock));
    }

    private String createGuestCartWithProduct(Long productId, String clientIp) throws Exception {
        AddToCartRequest addRequest = new AddToCartRequest(productId, 1);
        MvcResult result = mockMvc.perform(post(CART_ITEMS_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(addRequest))
                        .with(req -> {
                            req.setRemoteAddr(clientIp);
                            return req;
                        }))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path(FIELD_CART_TOKEN)
                .asText();
    }

    private void backdateCartUpdatedAt(String cartToken, LocalDateTime updatedAt) {
        entityManager.flush();
        entityManager.createQuery("UPDATE Cart c SET c.updatedAt = :expiredAt WHERE c.cartToken = :token")
                .setParameter("expiredAt", updatedAt)
                .setParameter("token", cartToken)
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("Anonymous GET /api/cart without token returns empty cart without inserting into DB")
    void shouldNotInsertDatabaseRowWhenAnonymousGetsCartWithoutToken() throws Exception {
        long cartsBefore = cartRepository.count();

        mockMvc.perform(get(CART_URL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(nullValue()))
                .andExpect(jsonPath("$.cartToken").value(nullValue()))
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.totalAmount").value(0.00))
                .andExpect(jsonPath("$.totalItems").value(0));

        assertThat(cartRepository.count()).isEqualTo(cartsBefore);
    }

    @Test
    @DisplayName("Anonymous removeCartItem and clearCart without existing cart do not insert into DB")
    void shouldNotInsertDatabaseRowWhenAnonymousRemovesOrClearsWithoutCart() throws Exception {
        Long productId = resolveProductWithMinimumStock(1);
        long cartsBefore = cartRepository.count();

        mockMvc.perform(delete(CART_ITEMS_URL + "/" + productId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(nullValue()))
                .andExpect(jsonPath("$.items").isEmpty());

        mockMvc.perform(delete(CART_URL))
                .andExpect(status().isNoContent());

        assertThat(cartRepository.count()).isEqualTo(cartsBefore);
    }

    @Test
    @DisplayName("GuestCartCleanupJob deletes abandoned guest carts older than 30 days while preserving active ones")
    void shouldDeleteOnlyExpiredGuestCartsDuringScheduledCleanup() throws Exception {
        Long productId = resolveProductWithMinimumStock(1);

        String oldCartToken = createGuestCartWithProduct(productId, "192.168.170.1");
        String recentCartToken = createGuestCartWithProduct(productId, "192.168.170.2");

        backdateCartUpdatedAt(oldCartToken, LocalDateTime.now().minusDays(31));

        guestCartCleanupJob.cleanupAbandonedGuestCarts();
        entityManager.flush();
        entityManager.clear();

        assertThat(cartRepository.findByCartTokenWithItems(oldCartToken)).isEmpty();
        assertThat(cartRepository.findByCartTokenWithItems(recentCartToken)).isPresent();
    }

    @Test
    @DisplayName("GuestCartCleanupJob preserves an older guest cart after recent cart item activity refreshes updatedAt")
    void shouldPreserveOldGuestCartAfterRecentActivityRefreshesUpdatedAt() throws Exception {
        Long productId = resolveProductWithMinimumStock(2);
        String cartToken = createGuestCartWithProduct(productId, "192.168.175.1");

        LocalDateTime thirtyOneDaysAgo = LocalDateTime.now().minusDays(31);
        backdateCartUpdatedAt(cartToken, thirtyOneDaysAgo);

        UpdateCartItemRequest updateRequest = new UpdateCartItemRequest(2);
        mockMvc.perform(put(CART_ITEMS_URL + "/" + productId)
                        .header(HEADER_CART_TOKEN, cartToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateRequest)))
                .andExpect(status().isOk());

        entityManager.flush();
        entityManager.clear();

        Cart refreshedCart = cartRepository.findByCartTokenWithItems(cartToken).orElseThrow();
        assertThat(refreshedCart.getUpdatedAt()).isAfter(thirtyOneDaysAgo);

        guestCartCleanupJob.cleanupAbandonedGuestCarts();
        entityManager.flush();
        entityManager.clear();

        assertThat(cartRepository.findByCartTokenWithItems(cartToken)).isPresent();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Concurrent GET /api/cart requests with the same X-Cart-Token both succeed with 200 OK without version conflicts")
    void shouldNotCauseVersionConflictWhenConcurrentRequestsReadSameGuestCart() throws Exception {
        Long productId = resolveProductWithMinimumStock(1);
        nonTransactionalCartToken = createGuestCartWithProduct(productId, "192.168.180.1");

        int threads = 2;
        CountDownLatch readyLatch = new CountDownLatch(threads);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threads);
        AtomicInteger okCount = new AtomicInteger();
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                executor.submit(() -> {
                    readyLatch.countDown();
                    try {
                        startLatch.await();
                        int status = mockMvc.perform(get(CART_URL)
                                        .header(HEADER_CART_TOKEN, nonTransactionalCartToken)
                                        .with(req -> {
                                            req.setRemoteAddr("192.168.180." + (10 + idx));
                                            return req;
                                        }))
                                .andReturn()
                                .getResponse()
                                .getStatus();
                        if (status == 200) {
                            okCount.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        errors.add(t);
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }
            assertThat(readyLatch.await(5, TimeUnit.SECONDS)).isTrue();
            startLatch.countDown();
            assertThat(doneLatch.await(10, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(errors).isEmpty();
        assertThat(okCount.get()).isEqualTo(2);
    }
}
