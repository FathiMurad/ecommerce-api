package com.ecommerce.api.util;

import com.ecommerce.api.entity.Product;
import com.ecommerce.api.repository.ProductRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Component
public class TestProductHelper {

    private final ProductRepository productRepository;

    public TestProductHelper(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    public Long getAvailableProductId() {
        return getAvailableProductIds(1).getFirst();
    }

    public List<Long> getAvailableProductIds(int count) {
        List<Long> ids = productRepository.findByStockQuantityGreaterThan(0, PageRequest.of(0, count)).stream()
                .map(Product::getId)
                .toList();
        assertThat(ids)
                .as("Expected at least %d products with available stock in test database", count)
                .hasSize(count);
        return ids;
    }
}
