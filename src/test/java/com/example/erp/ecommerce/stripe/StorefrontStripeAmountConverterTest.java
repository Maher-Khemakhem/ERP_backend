package com.example.erp.ecommerce.stripe;

import com.example.erp.shared.Money;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StorefrontStripeAmountConverterTest {
    private final StorefrontStripeAmountConverter converter =
            new StorefrontStripeAmountConverter(new BigDecimal("0.30"));

    @Test
    void minimumChargeUsesRoundedEurCents() {
        assertThat(converter.convert(Money.of(new BigDecimal("1.650"))).eurCents()).isEqualTo(50);
        assertThatThrownBy(() -> converter.convert(Money.of(new BigDecimal("1.649"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0.50");
    }
}
