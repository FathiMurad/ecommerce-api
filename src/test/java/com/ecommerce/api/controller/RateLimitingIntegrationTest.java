package com.ecommerce.api.controller;

import com.ecommerce.api.dto.request.LoginRequest;
import com.ecommerce.api.security.ratelimit.RateLimiterService;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying IP and account-based rate limiting, spoofing protection, and endpoint isolation.
 */
@SpringBootTest
@AutoConfigureMockMvc
class RateLimitingIntegrationTest {

    private static final String AUTH_LOGIN_URL = "/api/auth/login";
    private static final String PRODUCTS_URL = "/api/products";
    private static final String CHECKOUT_URL = "/api/orders/checkout";
    private static final String PAYMENTS_URL = "/api/payments/orders/ORD-NONEXISTENT";
    private static final String CART_URL = "/api/cart";
    private static final String CART_ITEMS_URL = "/api/cart/items";

    private static final String HEADER_RETRY_AFTER = "Retry-After";
    private static final String HEADER_X_FORWARDED_FOR = "X-Forwarded-For";

    private static final int AUTH_BURST_LIMIT = 20;
    private static final int LOGIN_LOCKOUT_THRESHOLD = 5;
    private static final int CHECKOUT_BURST_LIMIT = 20;
    private static final int PAYMENT_BURST_LIMIT = 20;
    private static final int CART_BURST_LIMIT = 60;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RateLimiterService rateLimiterService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        rateLimiterService.clear();
    }

    @AfterEach
    void tearDown() {
        rateLimiterService.clear();
    }

    private RequestPostProcessor remoteIp(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private ResultActions performLoginAttempt(String clientIp, String email, String password) throws Exception {
        LoginRequest request = LoginRequest.builder()
                .email(email)
                .password(password)
                .build();

        return mockMvc.perform(post(AUTH_LOGIN_URL)
                .with(remoteIp(clientIp))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)));
    }

    private void exhaustAuthBurstLimit(String clientIp, String emailPrefix) throws Exception {
        for (int i = 0; i < AUTH_BURST_LIMIT; i++) {
            performLoginAttempt(clientIp, emailPrefix + "." + i + "@example.com", "InvalidPass123")
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    @DisplayName("Should throttle authentication endpoint with HTTP 429 when burst limit is exceeded")
    void shouldThrottleAuthEndpointWith429WhenBurstLimitExceeded() throws Exception {
        String testIp = "198.51.100.1";

        exhaustAuthBurstLimit(testIp, "rate.ip");

        performLoginAttempt(testIp, "rate.ip.20@example.com", "InvalidPass123")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HEADER_RETRY_AFTER))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.error").value("Too Many Requests"))
                .andExpect(jsonPath("$.message").value(containsString("Rate limit exceeded")))
                .andExpect(jsonPath("$.timestamp").isString());
    }

    @Test
    @DisplayName("Should ignore spoofed X-Forwarded-For headers from untrusted clients")
    void shouldIgnoreSpoofedXForwardedForHeadersFromUntrustedClients() throws Exception {
        String realClientIp = "198.51.100.10";

        for (int i = 0; i < AUTH_BURST_LIMIT; i++) {
            LoginRequest badRequest = LoginRequest.builder()
                    .email("spoof.test." + i + "@example.com")
                    .password("InvalidPass123")
                    .build();

            mockMvc.perform(post(AUTH_LOGIN_URL)
                            .with(remoteIp(realClientIp))
                            .header(HEADER_X_FORWARDED_FOR, "203.0.113." + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(badRequest)))
                    .andExpect(status().isUnauthorized());
        }

        LoginRequest blockedRequest = LoginRequest.builder()
                .email("spoof.test.20@example.com")
                .password("InvalidPass123")
                .build();

        mockMvc.perform(post(AUTH_LOGIN_URL)
                        .with(remoteIp(realClientIp))
                        .header(HEADER_X_FORWARDED_FOR, "203.0.113.250")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(blockedRequest)))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    @DisplayName("Should lock out normalized email and IP combination with HTTP 429 after 5 failed login attempts from same IP")
    void shouldLockOutNormalizedEmailAndIpCombinationAfterFiveFailures() throws Exception {
        String targetEmail = "victim@example.com";
        String clientIp = "198.51.100.50";

        for (int i = 0; i < LOGIN_LOCKOUT_THRESHOLD; i++) {
            performLoginAttempt(clientIp, targetEmail, "WrongPass" + i)
                    .andExpect(status().isUnauthorized());
        }

        performLoginAttempt(clientIp, "VICTIM@Example.COM", "AnyPassword123")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HEADER_RETRY_AFTER))
                .andExpect(jsonPath("$.status").value(429));
    }

    @Test
    @DisplayName("Failed login attempts from an attacker IP do not lock out user on a clean victim IP")
    void shouldIsolateLoginLockoutPerClientIp() throws Exception {
        String targetEmail = "isolated@example.com";
        String attackerIp = "203.0.113.50";
        String victimIp = "198.51.100.80";

        for (int i = 0; i < LOGIN_LOCKOUT_THRESHOLD; i++) {
            performLoginAttempt(attackerIp, targetEmail, "WrongPass" + i)
                    .andExpect(status().isUnauthorized());
        }

        performLoginAttempt(attackerIp, targetEmail, "AnyPassword123")
                .andExpect(status().isTooManyRequests());

        performLoginAttempt(victimIp, targetEmail, "AnyPassword123")
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Should isolate rate limits per client IP so that other IPs remain unaffected")
    void shouldIsolateRateLimitsPerClientIp() throws Exception {
        String blockedIp = "198.51.100.2";
        String freshIp = "198.51.100.3";

        exhaustAuthBurstLimit(blockedIp, "iso.test");

        performLoginAttempt(blockedIp, "iso.extra@example.com", "InvalidPass123")
                .andExpect(status().isTooManyRequests());

        performLoginAttempt(freshIp, "iso.extra@example.com", "InvalidPass123")
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Public catalog endpoints should not be constrained by auth rate limits")
    void shouldNotConstrainPublicCatalogEndpointsWithAuthRateLimits() throws Exception {
        String testIp = "198.51.100.4";

        exhaustAuthBurstLimit(testIp, "pub.test");

        performLoginAttempt(testIp, "pub.extra@example.com", "InvalidPass123")
                .andExpect(status().isTooManyRequests());

        mockMvc.perform(get(PRODUCTS_URL)
                        .with(remoteIp(testIp)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Should throttle checkout endpoint with HTTP 429 when checkout burst limit is exceeded")
    void shouldThrottleCheckoutEndpointWith429WhenBurstLimitExceeded() throws Exception {
        String testIp = "198.51.100.5";

        for (int i = 0; i < CHECKOUT_BURST_LIMIT; i++) {
            mockMvc.perform(post(CHECKOUT_URL)
                            .with(remoteIp(testIp))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }

        mockMvc.perform(post(CHECKOUT_URL)
                        .with(remoteIp(testIp))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HEADER_RETRY_AFTER))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.error").value("Too Many Requests"));
    }

    @Test
    @DisplayName("Should throttle payment endpoints with HTTP 429 when payment burst limit is exceeded")
    void shouldThrottlePaymentEndpointsWith429WhenBurstLimitExceeded() throws Exception {
        String testIp = "198.51.100.6";

        for (int i = 0; i < PAYMENT_BURST_LIMIT; i++) {
            mockMvc.perform(post(PAYMENTS_URL)
                            .with(remoteIp(testIp))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }

        mockMvc.perform(post(PAYMENTS_URL)
                        .with(remoteIp(testIp))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HEADER_RETRY_AFTER))
                .andExpect(jsonPath("$.status").value(429));
    }

    @Test
    @DisplayName("Should throttle all cart endpoints (GET, POST, PUT, DELETE) with HTTP 429 when burst limit is exceeded")
    void shouldThrottleAllCartEndpointsWith429WhenBurstLimitExceeded() throws Exception {
        String testIp = "198.51.100.7";

        for (int i = 0; i < CART_BURST_LIMIT; i++) {
            mockMvc.perform(get(CART_URL)
                            .with(remoteIp(testIp)))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(get(CART_URL)
                        .with(remoteIp(testIp)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HEADER_RETRY_AFTER))
                .andExpect(jsonPath("$.status").value(429));

        mockMvc.perform(post(CART_ITEMS_URL)
                        .with(remoteIp(testIp))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isTooManyRequests());

        mockMvc.perform(put(CART_ITEMS_URL + "/1")
                        .with(remoteIp(testIp))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isTooManyRequests());

        mockMvc.perform(delete(CART_ITEMS_URL + "/1")
                        .with(remoteIp(testIp)))
                .andExpect(status().isTooManyRequests());

        mockMvc.perform(delete(CART_URL)
                        .with(remoteIp(testIp)))
                .andExpect(status().isTooManyRequests());
    }
}
