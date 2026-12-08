package com.ecommerce.api.dto.request;

import com.ecommerce.api.constant.MoneyConstants;
import com.ecommerce.api.constant.PaymentConstants;
import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.enums.PaymentMethod;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import org.jspecify.annotations.NonNull;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;

/**
 * Request payload for processing an order payment, including conditional card validation rules.
 */
@Builder
public record PaymentRequest(
        @NotNull(message = "Payment method is required")
        PaymentMethod paymentMethod,

        @DecimalMin(value = "0.01", message = "Payment amount must be greater than zero")
        @Digits(
                integer = MoneyConstants.PRECISION - MoneyConstants.SCALE,
                fraction = MoneyConstants.SCALE,
                message = "Payment amount format is invalid"
        )
        BigDecimal amount,

        @Pattern(regexp = CARD_NUMBER_REGEX, message = "Card number must be exactly 16 digits")
        String cardNumber,

        @Size(max = Order.CUSTOMER_NAME_MAX_LENGTH, message = "Card holder name must not exceed {max} characters")
        String cardHolderName,

        @Pattern(regexp = EXPIRY_REGEX, message = "Expiry format must be MM/YY")
        String expiryDate,

        @Pattern(regexp = CVV_REGEX, message = "CVV must be 3 or 4 digits")
        String cvv
) {
    private static final String CARD_NUMBER_REGEX = "^[0-9]{16}$";
    private static final String EXPIRY_REGEX = "^(0[1-9]|1[0-2])/[0-9]{2}$";
    private static final String CVV_REGEX = "^[0-9]{3,4}$";
    private static final DateTimeFormatter EXPIRY_FORMATTER = DateTimeFormatter.ofPattern("MM/yy");

    @JsonIgnore
    @AssertTrue(message = "Card number, card holder name, expiry date, and CVV are required for card payments")
    public boolean isCardDetailsPresentWhenRequired() {
        if (paymentMethod != PaymentMethod.CREDIT_CARD && paymentMethod != PaymentMethod.DEBIT_CARD) {
            return true;
        }
        return StringUtils.hasText(cardNumber)
                && StringUtils.hasText(cardHolderName)
                && StringUtils.hasText(expiryDate)
                && StringUtils.hasText(cvv);
    }

    @JsonIgnore
    @AssertTrue(message = "Card number failed Luhn checksum validation")
    public boolean isCardNumberValid() {
        if (cardNumber == null || !cardNumber.matches(CARD_NUMBER_REGEX)) {
            return true;
        }
        return cardNumber.endsWith(PaymentConstants.TEST_DECLINE_CARD_SUFFIX) || passesLuhn(cardNumber);
    }

    @JsonIgnore
    @AssertTrue(message = "Card has expired")
    public boolean isExpiryDateNotExpired() {
        if (expiryDate == null || !expiryDate.matches(EXPIRY_REGEX)) {
            return true;
        }
        YearMonth expiry = YearMonth.parse(expiryDate, EXPIRY_FORMATTER);
        return !expiry.isBefore(YearMonth.now());
    }

    private static boolean passesLuhn(String digits) {
        int sum = 0;
        boolean doubleDigit = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int digit = digits.charAt(i) - '0';
            if (doubleDigit) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            doubleDigit = !doubleDigit;
        }
        return sum % 10 == 0;
    }

    @Override
    public @NonNull String toString() {
        return "PaymentRequest[" +
                "paymentMethod=" + paymentMethod +
                ", amount=" + amount +
                ", cardNumber=***" +
                ", cardHolderName=" + cardHolderName +
                ", expiryDate=" + expiryDate +
                ", cvv=***]";
    }
}
