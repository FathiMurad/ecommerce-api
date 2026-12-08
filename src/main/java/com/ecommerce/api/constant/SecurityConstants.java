package com.ecommerce.api.constant;

/**
 * Defines shared authentication and credential validation constants across the system.
 */
public final class SecurityConstants {

    // Upper bound to prevent oversized-input abuse
    public static final int PASSWORD_MAX_LENGTH = 128;

    private SecurityConstants() {
    }
}
