package com.ecommerce.api.controller;

import com.ecommerce.api.dto.request.CheckoutRequest;
import com.ecommerce.api.dto.request.UpdateOrderStatusRequest;
import com.ecommerce.api.dto.response.OrderResponse;
import com.ecommerce.api.dto.response.PagedResponse;
import com.ecommerce.api.entity.User;
import com.ecommerce.api.security.SecurityUser;
import com.ecommerce.api.service.OrderService;
import com.ecommerce.api.util.PageRequests;
import com.ecommerce.api.util.SortFields;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller for managing order checkout, tracking, status transitions, and customer order history.
 */
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
@Tag(name = "Orders", description = "Endpoints for order placement, tracking, lifecycle transitions, and order history")
class OrderController {

    private static final String DEFAULT_SORT_FIELD = "createdAt";

    private final OrderService orderService;

    @Operation(
            summary = "Execute order checkout",
            description = "Converts items in the active cart into a PENDING order awaiting payment, decrements stock atomically, and clears the cart. "
                    + "For authenticated users, customer name and email are resolved from the user account rather than the request body."
    )
    @ApiResponses(value = {
            @ApiResponse(
                    responseCode = "201",
                    description = "Order placed successfully in PENDING status",
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))
            ),
            @ApiResponse(responseCode = "400", description = "Cart is empty or invalid checkout payload", content = @Content),
            @ApiResponse(responseCode = "404", description = "Cart not found", content = @Content),
            @ApiResponse(responseCode = "409", description = "Insufficient stock", content = @Content),
            @ApiResponse(responseCode = "429", description = "Too many checkout requests - rate limit exceeded", content = @Content)
    })
    @PostMapping("/checkout")
    public ResponseEntity<OrderResponse> checkout(
            @AuthenticationPrincipal SecurityUser securityUser,
            @Parameter(description = "Anonymous cart session token (required for guest checkout)")
            @RequestHeader(value = "X-Cart-Token", required = false) String cartToken,
            @Valid @RequestBody CheckoutRequest request
    ) {
        User user = ControllerUtils.extractUser(securityUser);
        OrderResponse order = orderService.checkout(user, cartToken, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(order);
    }

    @Operation(
            summary = "Get current user order history (Paginated)",
            description = "Retrieves paginated order history for the currently authenticated user. Requires authentication.",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @ApiResponses(value = {
            @ApiResponse(
                    responseCode = "200",
                    description = "Successfully retrieved order history",
                    content = @Content(schema = @Schema(implementation = PagedResponse.class))
            ),
            @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content)
    })
    @GetMapping("/my-orders")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<PagedResponse<OrderResponse>> getMyOrders(
            @AuthenticationPrincipal SecurityUser securityUser,
            @Parameter(description = "Zero-based page index")
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Number of records per page (max 100)")
            @RequestParam(defaultValue = "10") int size,
            @Parameter(description = "Sorting property: id, createdAt, totalAmount, status")
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @Parameter(description = "Sorting direction: asc or desc")
            @RequestParam(defaultValue = "desc") String sortDirection
    ) {
        User user = ControllerUtils.extractUser(securityUser);
        Pageable pageable = toOrderPageable(page, size, sortBy, sortDirection);
        PagedResponse<OrderResponse> orders = orderService.getMyOrders(user, pageable);
        return ResponseEntity.ok(orders);
    }

    @Operation(
            summary = "Update order status",
            description = "Administratively updates the lifecycle status of an order according to the state machine rules. Requires ROLE_ADMIN.",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @ApiResponses(value = {
            @ApiResponse(
                    responseCode = "200",
                    description = "Order status updated successfully",
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))
            ),
            @ApiResponse(responseCode = "400", description = "Invalid status value", content = @Content),
            @ApiResponse(responseCode = "403", description = "Access denied - Administrator role required", content = @Content),
            @ApiResponse(responseCode = "404", description = "Order not found", content = @Content),
            @ApiResponse(responseCode = "409", description = "Illegal status transition or terminal order state", content = @Content)
    })
    @PatchMapping("/{trackingNumber}/status")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<OrderResponse> updateOrderStatus(
            @Parameter(description = "Order tracking number", required = true)
            @PathVariable String trackingNumber,
            @Valid @RequestBody UpdateOrderStatusRequest request
    ) {
        OrderResponse updatedOrder = orderService.updateOrderStatus(trackingNumber, request.status());
        return ResponseEntity.ok(updatedOrder);
    }

    @Operation(
            summary = "Get order by tracking number",
            description = "Retrieves order details by its unique tracking number. Subject to ownership or admin access control."
    )
    @ApiResponses(value = {
            @ApiResponse(
                    responseCode = "200",
                    description = "Order retrieved successfully",
                    content = @Content(schema = @Schema(implementation = OrderResponse.class))
            ),
            @ApiResponse(responseCode = "404", description = "Order not found", content = @Content)
    })
    @GetMapping("/{trackingNumber}")
    public ResponseEntity<OrderResponse> getOrderByTrackingNumber(
            @AuthenticationPrincipal SecurityUser securityUser,
            @Parameter(description = "Order tracking number", required = true)
            @PathVariable String trackingNumber
    ) {
        User viewer = ControllerUtils.extractUser(securityUser);
        OrderResponse order = orderService.getOrderByTrackingNumber(trackingNumber, viewer);
        return ResponseEntity.ok(order);
    }

    @Operation(
            summary = "Get orders by customer email (Paginated)",
            description = "Retrieves order history filtered by customer email. Restricted to ROLE_ADMIN.",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @ApiResponses(value = {
            @ApiResponse(
                    responseCode = "200",
                    description = "Successfully retrieved orders for email",
                    content = @Content(schema = @Schema(implementation = PagedResponse.class))
            ),
            @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content),
            @ApiResponse(responseCode = "403", description = "Access denied - Administrator role required", content = @Content)
    })
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<PagedResponse<OrderResponse>> getOrdersByCustomerEmail(
            @Parameter(description = "Target customer email address", required = true)
            @RequestParam String customerEmail,
            @Parameter(description = "Zero-based page index")
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Number of records per page (max 100)")
            @RequestParam(defaultValue = "10") int size,
            @Parameter(description = "Sorting property: id, createdAt, totalAmount, status")
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @Parameter(description = "Sorting direction: asc or desc")
            @RequestParam(defaultValue = "desc") String sortDirection
    ) {
        Pageable pageable = toOrderPageable(page, size, sortBy, sortDirection);
        PagedResponse<OrderResponse> orders = orderService.getOrdersByCustomerEmail(customerEmail, pageable);
        return ResponseEntity.ok(orders);
    }

    private Pageable toOrderPageable(int page, int size, String sortBy, String sortDirection) {
        return PageRequests.from(page, size, sortBy, sortDirection, SortFields.ORDER_SORT_FIELDS, DEFAULT_SORT_FIELD);
    }
}
