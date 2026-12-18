package com.paywatch.banking.common;

import java.math.BigDecimal;

public final class Money {

    private Money() {
    }

    /** Positive, at most 2 decimals, fits NUMERIC(19,2). */
    public static boolean isValidAmount(BigDecimal amount) {
        return amount != null
                && amount.signum() > 0
                && amount.scale() <= 2
                && amount.precision() - amount.scale() <= 17;
    }

    /** Always scale 2. Only call after isValidAmount (so no rounding happens). */
    public static BigDecimal normalize(BigDecimal amount) {
        return amount.setScale(2);
    }
}
