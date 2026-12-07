package com.ecommerce.api.service.impl;

import com.ecommerce.api.dto.response.OrderResponse;
import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.User;
import com.ecommerce.api.entity.enums.Role;
import com.ecommerce.api.exception.ResourceNotFoundException;
import com.ecommerce.api.repository.OrderRepository;
import com.ecommerce.api.security.OrderAccessPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests verifying IDOR prevention, role-based access enforcement, and guest PII redaction on order retrieval.
 */
@ExtendWith(MockitoExtension.class)
class OrderSecurityIdorTest {

    private static final String CUSTOMER_ORDER_TRACKING = "ORD-TEST123456";

    @Mock
    private OrderRepository orderRepository;

    @Spy
    private OrderAccessPolicy orderAccessPolicy = new OrderAccessPolicy();

    @InjectMocks
    private OrderServiceImpl orderService;

    private User buildUser(Long id, String email, Role role) {
        return User.builder()
                .id(id)
                .email(email)
                .role(role)
                .build();
    }

    private Order buildOrder(Long id, String trackingNumber, User owner) {
        return Order.builder()
                .id(id)
                .trackingNumber(trackingNumber)
                .user(owner)
                .customerName("Jane Doe")
                .customerEmail("jane@test.com")
                .shippingAddress("123 Main St")
                .items(new ArrayList<>())
                .build();
    }

    @Test
    @DisplayName("User B must receive 404 (ResourceNotFoundException) when accessing User A's order to prevent IDOR oracle")
    void shouldThrowNotFoundWhenUserAccessesAnotherUsersOrder() {
        User owner = buildUser(1L, "owner@test.com", Role.ROLE_CUSTOMER);
        User attacker = buildUser(2L, "attacker@test.com", Role.ROLE_CUSTOMER);
        Order order = buildOrder(10L, CUSTOMER_ORDER_TRACKING, owner);

        when(orderRepository.getByTrackingNumberOrThrow(CUSTOMER_ORDER_TRACKING)).thenReturn(order);

        assertThrows(
                ResourceNotFoundException.class,
                () -> orderService.getOrderByTrackingNumber(CUSTOMER_ORDER_TRACKING, attacker)
        );

        verify(orderAccessPolicy).assertCanAccess(order, attacker);
    }

    @Test
    @DisplayName("Owner must receive full customer details when retrieving their registered order")
    void shouldReturnCustomerDetailsToRegisteredOrderOwner() {
        User owner = buildUser(1L, "owner@test.com", Role.ROLE_CUSTOMER);
        Order order = buildOrder(10L, CUSTOMER_ORDER_TRACKING, owner);

        when(orderRepository.getByTrackingNumberOrThrow(CUSTOMER_ORDER_TRACKING)).thenReturn(order);

        OrderResponse response = orderService.getOrderByTrackingNumber(CUSTOMER_ORDER_TRACKING, owner);

        assertNotNull(response);
        assertEquals("Jane Doe", response.customerName());
        assertEquals("jane@test.com", response.customerEmail());
        assertEquals("123 Main St", response.shippingAddress());
        verify(orderAccessPolicy).assertCanAccess(order, owner);
    }

    @Test
    @DisplayName("Admin must be allowed to access any user's order with full customer details")
    void shouldAllowAdminToAccessAnyOrder() {
        User owner = buildUser(1L, "owner@test.com", Role.ROLE_CUSTOMER);
        User admin = buildUser(99L, "admin@test.com", Role.ROLE_ADMIN);
        Order order = buildOrder(10L, CUSTOMER_ORDER_TRACKING, owner);

        when(orderRepository.getByTrackingNumberOrThrow(CUSTOMER_ORDER_TRACKING)).thenReturn(order);

        OrderResponse response = orderService.getOrderByTrackingNumber(CUSTOMER_ORDER_TRACKING, admin);

        assertNotNull(response);
        assertEquals("Jane Doe", response.customerName());
        assertEquals("jane@test.com", response.customerEmail());
        assertEquals("123 Main St", response.shippingAddress());
        verify(orderAccessPolicy).assertCanAccess(order, admin);
    }

    @Test
    @DisplayName("Guest order lookup must redact customer PII while returning order items and status")
    void shouldRedactCustomerPiiOnGuestOrderLookup() {
        String guestTrackingNumber = "ORD-GUEST12345";
        Order guestOrder = buildOrder(11L, guestTrackingNumber, null);

        when(orderRepository.getByTrackingNumberOrThrow(guestTrackingNumber)).thenReturn(guestOrder);

        OrderResponse response = orderService.getOrderByTrackingNumber(guestTrackingNumber, null);

        assertNotNull(response);
        assertEquals(guestTrackingNumber, response.trackingNumber());
        assertNull(response.customerName());
        assertNull(response.customerEmail());
        assertNull(response.shippingAddress());
        verify(orderAccessPolicy).assertCanAccess(guestOrder, null);
    }
}
