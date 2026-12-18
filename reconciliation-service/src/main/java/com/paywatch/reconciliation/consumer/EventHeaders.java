package com.paywatch.reconciliation.consumer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;

/** Reads eventId / correlationId from the Kafka record headers and puts them in the MDC, so every log line carries them. */
public final class EventHeaders {

    public static final String EVENT_ID = "eventId";
    public static final String CORRELATION_ID = "correlationId";

    private EventHeaders() {
    }

    public static String get(ConsumerRecord<?, ?> record, String name) {
        Header h = record.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }

    public static void bind(ConsumerRecord<?, ?> record) {
        put(CORRELATION_ID, get(record, CORRELATION_ID));
        put(EVENT_ID, get(record, EVENT_ID));
    }

    public static void clear() {
        MDC.remove(CORRELATION_ID);
        MDC.remove(EVENT_ID);
    }

    /** For code that runs outside the listener (error handler, dead-letter recoverer): bind, run, restore. */
    public static void runWith(ConsumerRecord<?, ?> record, Runnable action) {
        String oldCorrelation = MDC.get(CORRELATION_ID);
        String oldEvent = MDC.get(EVENT_ID);
        bind(record);
        try {
            action.run();
        } finally {
            put(CORRELATION_ID, oldCorrelation);
            put(EVENT_ID, oldEvent);
        }
    }

    private static void put(String key, String value) {
        if (value == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, value);
        }
    }
}
