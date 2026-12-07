package com.example.erp.ecommerce.stripe;

import com.example.erp.shared.Money;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Converts the storefront's TND amount into the EUR minor units required by Stripe. */
@Component
class StorefrontStripeAmountConverter {

    static final long MINIMUM_AMOUNT_CENTS = 50;
    static final long MAXIMUM_AMOUNT_CENTS = 99_999_999;

    private final BigDecimal rate;

    StorefrontStripeAmountConverter(@Value("${app.stripe.tnd-to-eur-rate:0}") BigDecimal rate) {
        this.rate = rate;
    }

    boolean configured() {
        return rate.signum() > 0;
    }

    BigDecimal rate() {
        return rate;
    }

    ConvertedAmount convert(Money amount) {
        if (!configured()) {
            throw new IllegalStateException("Storefront Stripe test mode is not configured");
        }
        long cents = amount.amount().multiply(rate).movePointRight(2)
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
        if (cents < MINIMUM_AMOUNT_CENTS || cents > MAXIMUM_AMOUNT_CENTS) {
            throw new IllegalArgumentException("Converted EUR charge must be between 0.50 and 999,999.99");
        }
        return new ConvertedAmount(amount.amount(), cents, rate);
    }

    record ConvertedAmount(BigDecimal tndAmount, long eurCents, BigDecimal rate) {
    }
}
