package com.paywatch.banking.idempotency;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class RequestHashTest {

    @Test
    void amountIsNormalisedToTwoDecimals() {
        String h = RequestHash.of("ACC-1", "ACC-2", new BigDecimal("500.00"));
        assertThat(RequestHash.of("ACC-1", "ACC-2", new BigDecimal("500"))).isEqualTo(h);
        assertThat(RequestHash.of("ACC-1", "ACC-2", new BigDecimal("500.0"))).isEqualTo(h);
        assertThat(RequestHash.of("ACC-1", "ACC-2", new BigDecimal("5E+2"))).isEqualTo(h);
        assertThat(h).hasSize(64).matches("[0-9a-f]+");
    }

    @Test
    void anyChangeInFromToOrAmountChangesTheHash() {
        String h = RequestHash.of("ACC-1", "ACC-2", new BigDecimal("500.00"));
        assertThat(RequestHash.of("ACC-2", "ACC-1", new BigDecimal("500.00"))).isNotEqualTo(h);
        assertThat(RequestHash.of("ACC-1", "ACC-3", new BigDecimal("500.00"))).isNotEqualTo(h);
        assertThat(RequestHash.of("ACC-1", "ACC-2", new BigDecimal("500.01"))).isNotEqualTo(h);
        // invalid 3-decimal amounts never collide with a valid one
        assertThat(RequestHash.normalise(new BigDecimal("1.234"))).isEqualTo("1.234");
    }
}
