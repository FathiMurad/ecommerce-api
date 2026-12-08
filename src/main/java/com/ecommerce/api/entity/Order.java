package com.ecommerce.api.entity;

import com.ecommerce.api.constant.MoneyConstants;
import com.ecommerce.api.entity.enums.OrderStatus;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * JPA entity representing a customer purchase order, including tracking details, shipping snapshot, and lifecycle state.
 */
@Entity
@Table(
        name = "orders",
        indexes = {
                @Index(name = "idx_order_customer_email", columnList = "customer_email"),
                @Index(name = "idx_order_user_id", columnList = "user_id"),
                @Index(name = "idx_order_status", columnList = "status")
        }
)
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class Order {

    public static final int TRACKING_NUMBER_MAX_LENGTH = 64;
    public static final int CUSTOMER_EMAIL_MAX_LENGTH = 150;
    public static final int CUSTOMER_NAME_MAX_LENGTH = 100;
    public static final int SHIPPING_ADDRESS_MAX_LENGTH = 255;
    public static final int STATUS_MAX_LENGTH = 30;
    public static final int TOTAL_AMOUNT_PRECISION = MoneyConstants.PRECISION;
    public static final int TOTAL_AMOUNT_SCALE = MoneyConstants.SCALE;

    /**
     * Batch size for loading lazily-fetched order items.
     * Mitigates the N+1 SELECT problem by loading items for up to 50 parent orders simultaneously.
     */
    public static final int ITEMS_BATCH_SIZE = 50;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Setter(AccessLevel.NONE)
    private Long id;

    @Column(name = "tracking_number", nullable = false, unique = true, length = TRACKING_NUMBER_MAX_LENGTH)
    private String trackingNumber;

    /**
     * Authenticated user owning this order. Nullable for guest checkouts.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    @Column(name = "customer_email", nullable = false, length = CUSTOMER_EMAIL_MAX_LENGTH)
    private String customerEmail;

    @Column(name = "customer_name", nullable = false, length = CUSTOMER_NAME_MAX_LENGTH)
    private String customerName;

    @Column(name = "shipping_address", nullable = false, length = SHIPPING_ADDRESS_MAX_LENGTH)
    private String shippingAddress;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = STATUS_MAX_LENGTH)
    private OrderStatus status;

    @Column(name = "total_amount", nullable = false, precision = TOTAL_AMOUNT_PRECISION, scale = TOTAL_AMOUNT_SCALE)
    private BigDecimal totalAmount;

    @BatchSize(size = ITEMS_BATCH_SIZE)
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @Builder.Default
    private List<OrderItem> items = new ArrayList<>();

    @Version
    @Setter(AccessLevel.NONE)
    private Integer version;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    @Setter(AccessLevel.NONE)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    @Setter(AccessLevel.NONE)
    private LocalDateTime updatedAt;

    public void addItem(OrderItem item) {
        if (item == null) {
            return;
        }

        this.items.add(item);
        item.setOrder(this);
    }

    public BigDecimal calculateTotalAmount() {
        BigDecimal total = BigDecimal.ZERO;

        for (OrderItem item : this.items) {
            if (item != null && item.getSubtotal() != null) {
                total = total.add(item.getSubtotal());
            }
        }

        return total;
    }
}
