package com.ecommerce.api.dto.response;

import lombok.Builder;
import org.jspecify.annotations.NonNull;

/**
 * Response payload containing the JWT issued upon successful authentication.
 */
@Builder
public record AuthenticationResponse(
        String token
) {
    @Override
    public @NonNull String toString() {
        return "AuthenticationResponse[token=***]";
    }
}
