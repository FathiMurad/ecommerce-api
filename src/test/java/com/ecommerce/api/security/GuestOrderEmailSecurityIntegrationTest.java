package com.ecommerce.api.security;

import com.ecommerce.api.util.IntegrationTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static com.ecommerce.api.util.IntegrationTestSupport.BEARER_PREFIX;
import static com.ecommerce.api.util.IntegrationTestSupport.HEADER_AUTHORIZATION;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying account takeover prevention, guest order PII masking, and isolation between guest orders and registered accounts.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class GuestOrderEmailSecurityIntegrationTest {

    private static final String ORDERS_URL = "/api/orders";
    private static final String ORDER_BY_TRACKING_URL = "/api/orders/";
    private static final String MY_ORDERS_URL = "/api/orders/my-orders";
    private static final String PARAM_CUSTOMER_EMAIL = "customerEmail";
    private static final String FIELD_TRACKING_NUMBER = "trackingNumber";
    private static final String DEFAULT_TEST_PASSWORD = "Password@123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private IntegrationTestSupport testSupport;

    @Test
    @DisplayName("Newly registered customer with same email as prior guest order cannot access it via email lookup")
    void shouldPreventNewlyRegisteredCustomerFromAccessingPriorGuestOrderViaEmail() throws Exception {
        String victimEmail = "victim-" + UUID.randomUUID() + "@example.com";
        Long productId = testSupport.resolveProductWithMinimumStock(1);

        // 1. Create a guest order with victimEmail
        JsonNode orderNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 1, "Guest Victim", victimEmail, "Secret Street 42, Tel Aviv"
        );
        String guestTrackingNumber = orderNode.path(FIELD_TRACKING_NUMBER).asText();

        // 2. Register a new customer account using the exact same email address
        String customerToken = testSupport.registerCustomerAndGetToken(
                mockMvc, "Account", "Squatter", victimEmail, DEFAULT_TEST_PASSWORD
        );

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
        String adminToken = testSupport.obtainAdminToken(mockMvc);
        mockMvc.perform(get(ORDERS_URL)
                        .param(PARAM_CUSTOMER_EMAIL, victimEmail)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0]." + FIELD_TRACKING_NUMBER).value(guestTrackingNumber));
    }

    @Test
    @DisplayName("Guest order tracking endpoint masks customer PII for non-admin callers and exposes it to ADMIN")
    void shouldMaskGuestOrderPiiForNonAdminAndExposeToAdmin() throws Exception {
        String guestEmail = "pii-check-" + UUID.randomUUID() + "@example.com";
        String guestName = "Masked Guest";
        String guestAddress = "Private Avenue 10, Haifa";
        Long productId = testSupport.resolveProductWithMinimumStock(1);

        JsonNode orderNode = testSupport.checkoutGuestOrder(
                mockMvc, productId, 1, guestName, guestEmail, guestAddress
        );
        String trackingNumber = orderNode.path(FIELD_TRACKING_NUMBER).asText();

        // 1. Unauthenticated tracking lookup returns status & items, but masks customer PII
        mockMvc.perform(get(ORDER_BY_TRACKING_URL + trackingNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trackingNumber").value(trackingNumber))
                .andExpect(jsonPath("$.customerName").value(nullValue()))
                .andExpect(jsonPath("$.customerEmail").value(nullValue()))
                .andExpect(jsonPath("$.shippingAddress").value(nullValue()));

        // 2. Non-admin authenticated customer lookup also masks unlinked guest order PII
        String customerToken = testSupport.registerCustomerAndGetToken(
                mockMvc, "Other", "Customer", "other-" + UUID.randomUUID() + "@example.com", DEFAULT_TEST_PASSWORD
        );
        mockMvc.perform(get(ORDER_BY_TRACKING_URL + trackingNumber)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trackingNumber").value(trackingNumber))
                .andExpect(jsonPath("$.customerName").value(nullValue()))
                .andExpect(jsonPath("$.customerEmail").value(nullValue()))
                .andExpect(jsonPath("$.shippingAddress").value(nullValue()));

        // 3. ROLE_ADMIN tracking lookup returns full customer PII
        String adminToken = testSupport.obtainAdminToken(mockMvc);
        mockMvc.perform(get(ORDER_BY_TRACKING_URL + trackingNumber)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trackingNumber").value(trackingNumber))
                .andExpect(jsonPath("$.customerName").value(guestName))
                .andExpect(jsonPath("$.customerEmail").value(guestEmail))
                .andExpect(jsonPath("$.shippingAddress").value(guestAddress));
    }
}
