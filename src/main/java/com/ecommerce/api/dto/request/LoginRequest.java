package com.ecommerce.api.dto.request;

import com.ecommerce.api.constant.SecurityConstants;
import com.ecommerce.api.entity.User;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import org.jspecify.annotations.NonNull;

/**
 * Request payload containing credentials for user authentication.
 */
@Builder
public record LoginRequest(
        @NotBlank(message = "Email is required")
        @Email(message = "Email format is not valid")
        @Size(max = User.EMAIL_MAX_LENGTH, message = "Email must not exceed {max} characters")
        String email,

        @NotBlank(message = "Password is required")
        @Size(max = SecurityConstants.PASSWORD_MAX_LENGTH, message = "Password must not exceed {max} characters")
        String password
) {
    @Override
    public @NonNull String toString() {
        return "LoginRequest[email=" + email + ", password=***]";
    }
}
