package com.ecommerce.api.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * JPA entity representing a shopping cart session for authenticated users and anonymous guests.
 */
@Entity
@Table(name = "carts", indexes = {@Index(name = "idx_cart_user_id", columnList = "user_id")})
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class Cart {

    public static final int CART_TOKEN_MAX_LENGTH = 64;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Setter(AccessLevel.NONE)
    private Long id;

    @Column(name = "cart_token", nullable = false, unique = true, length = CART_TOKEN_MAX_LENGTH)
    private String cartToken;

    /**
     * The authenticated user owning this cart. Null for anonymous/guest sessions.
     */
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    @OneToMany(mappedBy = "cart", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @Builder.Default
    private List<CartItem> items = new ArrayList<>();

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

    @PrePersist
    protected void onCreate() {
        if (this.cartToken == null || this.cartToken.isBlank()) {
            this.cartToken = UUID.randomUUID().toString();
        }
        if (this.updatedAt == null) {
            this.updatedAt = LocalDateTime.now();
        }
    }

    /**
     * Explicitly updates the parent cart activity timestamp so modifying inverse mappedBy CartItem rows
     * reliably refreshes updatedAt for GuestCartCleanupJob.
     */
    public void markActive() {
        this.updatedAt = LocalDateTime.now();
    }

    public void addProduct(Product product, int quantity) {
        if (product == null || product.getId() == null || quantity <= 0) {
            return;
        }

        findItemByProductId(product.getId()).ifPresentOrElse(
                existingItem -> existingItem.setQuantity(existingItem.getQuantity() + quantity),
                () -> {
                    CartItem newItem = CartItem.builder().cart(this).product(product).quantity(quantity).build();
                    this.items.add(newItem);
                }
        );
        markActive();
    }

    public void removeProduct(Long productId) {
        if (productId == null) {
            return;
        }

        findItemByProductId(productId).ifPresent(itemToRemove -> {
            this.items.remove(itemToRemove);
            itemToRemove.setCart(null);
            markActive();
        });
    }

    public BigDecimal calculateTotalAmount() {
        BigDecimal total = BigDecimal.ZERO;

        for (CartItem item : this.items) {
            if (item != null && item.getSubtotal() != null) {
                total = total.add(item.getSubtotal());
            }
        }

        return total;
    }

    public void clear() {
        for (CartItem item : this.items) {
            if (item != null) {
                item.setCart(null);
            }
        }

        this.items.clear();
        markActive();
    }

    public Optional<CartItem> findItemByProductId(Long productId) {
        if (productId == null) {
            return Optional.empty();
        }

        return this.items.stream()
                .filter(item -> item.getProduct() != null && productId.equals(item.getProduct().getId()))
                .findFirst();
    }
}
