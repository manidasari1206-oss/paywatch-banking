package com.paywatch.banking.logging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.banking.common.CorrelationId;
import com.paywatch.banking.common.Idempotency;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Writes one JSON object per line to the "paywatch.transactions" logger (-> logs/transactions.log). */
@Component
public class TransactionEventLogger {

    private static final Logger TX_LOG = LoggerFactory.getLogger("paywatch.transactions");
    private static final Logger LOG = LoggerFactory.getLogger(TransactionEventLogger.class);

    private final ObjectMapper objectMapper;

    public TransactionEventLogger(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void log(String event, String from, String to, BigDecimal amount,
                    String status, String reason, Long durationMs) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("ts", Instant.now().toString());
        fields.put("event", event);
        fields.put("correlationId", CorrelationId.current());
        putIfPresent(fields, "idempotencyKey", MDC.get(Idempotency.MDC_KEY));
        putIfPresent(fields, "from", from);
        putIfPresent(fields, "to", to);
        putIfPresent(fields, "amount", amount == null ? null : amount.toPlainString());
        fields.put("status", status);
        putIfPresent(fields, "reason", reason);
        putIfPresent(fields, "durationMs", durationMs);
        try {
            TX_LOG.info(objectMapper.writeValueAsString(fields));
        } catch (JsonProcessingException e) {
            // Audit logging must never break a payment
            LOG.warn("event=TX_LOG_FAILED event_name={}", event);
        }
    }

    private static void putIfPresent(Map<String, Object> fields, String key, Object value) {
        if (value != null) {
            fields.put(key, value);
        }
    }
}
