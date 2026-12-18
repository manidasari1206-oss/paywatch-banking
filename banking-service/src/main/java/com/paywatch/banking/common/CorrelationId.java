package com.paywatch.banking.common;

import org.slf4j.MDC;

public final class CorrelationId {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    private CorrelationId() {
    }

    /** The correlation id of the current request/thread, or null outside a request. */
    public static String current() {
        return MDC.get(MDC_KEY);
    }
}
