package com.ecommerce.api.constant;

/**
 * Defines shared payment processing and gateway simulation constants.
 */
public final class PaymentConstants {

    /**
     * Card number suffix used to bypass Luhn validation and simulate an issuing-bank decline.
     */
    public static final String TEST_DECLINE_CARD_SUFFIX = "0000";

    private PaymentConstants() {
    }
}
