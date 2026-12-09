package com.ecommerce.api.util;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Set;

/**
 * Builds bounded, whitelist-validated {@link Pageable} instances to prevent oversized queries and invalid sort fields.
 */
public final class PageRequestUtils {

    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private PageRequestUtils() {
    }

    public static Pageable raw(int page, int size, String sortBy, String sortDirection) {
        int safePage = Math.max(page, 0);
        int safeSize = (size <= 0) ? DEFAULT_PAGE_SIZE : size;
        Sort.Direction direction = "desc".equalsIgnoreCase(sortDirection) ? Sort.Direction.DESC : Sort.Direction.ASC;

        if (sortBy == null || sortBy.isBlank()) {
            return PageRequest.of(safePage, safeSize);
        }
        return PageRequest.of(safePage, safeSize, Sort.by(direction, sortBy.trim()));
    }

    public static Pageable safe(Pageable in, Set<String> allowedSortProperties, String defaultSortProperty) {
        return safe(in, allowedSortProperties, defaultSortProperty, Sort.Direction.ASC);
    }

    public static Pageable safe(
            Pageable in,
            Set<String> allowedSortProperties,
            String defaultSortProperty,
            Sort.Direction defaultDirection
    ) {
        Sort.Direction resolvedDirection = (defaultDirection != null) ? defaultDirection : Sort.Direction.ASC;

        if (in == null) {
            return PageRequest.of(0, DEFAULT_PAGE_SIZE, Sort.by(resolvedDirection, defaultSortProperty));
        }

        // Discard unapproved sort fields to prevent PropertyReferenceException or column enumeration
        List<Sort.Order> safeOrders = in.getSort().stream()
                .filter(order -> allowedSortProperties.contains(order.getProperty()))
                .toList();

        Sort safeSort = safeOrders.isEmpty()
                ? Sort.by(resolvedDirection, defaultSortProperty)
                : Sort.by(safeOrders);

        int size = in.getPageSize() <= 0 ? DEFAULT_PAGE_SIZE : Math.min(in.getPageSize(), MAX_PAGE_SIZE);
        int page = Math.max(in.getPageNumber(), 0);

        return PageRequest.of(page, size, safeSort);
    }

    public static Pageable from(
            int page,
            int size,
            String sortBy,
            String sortDirection,
            Set<String> allowedSortProperties,
            String defaultSortProperty
    ) {
        int safePage = Math.max(page, 0);
        int safeSize = (size <= 0) ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);

        String property = (sortBy != null && allowedSortProperties.contains(sortBy.trim()))
                ? sortBy.trim()
                : defaultSortProperty;

        Sort.Direction direction = "desc".equalsIgnoreCase(sortDirection) ? Sort.Direction.DESC : Sort.Direction.ASC;

        return PageRequest.of(safePage, safeSize, Sort.by(direction, property));
    }
}
