package com.ecommerce.api.dto.request;

import com.ecommerce.api.entity.User;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import org.jspecify.annotations.NonNull;

/**
 * Request payload containing user details and credentials for new account registration.
 */
@Builder
public record RegisterRequest(
        @NotBlank(message = "First name is required")
        @Size(max = User.FIRST_NAME_MAX_LENGTH, message = "First name must not exceed {max} characters")
        String firstName,

        @NotBlank(message = "Last name is required")
        @Size(max = User.LAST_NAME_MAX_LENGTH, message = "Last name must not exceed {max} characters")
        String lastName,

        @NotBlank(message = "Email is required")
        @Email(message = "Email format is not valid")
        @Size(max = User.EMAIL_MAX_LENGTH, message = "Email must not exceed {max} characters")
        String email,

        @NotBlank(message = "Password is required")
        @Size(
                min = RegisterRequest.RAW_PASSWORD_MIN_LENGTH,
                max = RegisterRequest.RAW_PASSWORD_MAX_LENGTH,
                message = "Password must be between {min} and {max} characters"
        )
        String password
) {
    public static final int RAW_PASSWORD_MIN_LENGTH = 8;

    // Capped at 72 characters to align with BCrypt's 72-byte input limit and prevent truncation or hashing DoS
    public static final int RAW_PASSWORD_MAX_LENGTH = 72;

    @Override
    public @NonNull String toString() {
        return "RegisterRequest[" +
                "firstName=" + firstName +
                ", lastName=" + lastName +
                ", email=" + email +
                ", password=***]";
    }
}
