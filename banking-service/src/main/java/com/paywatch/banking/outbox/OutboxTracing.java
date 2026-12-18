package com.paywatch.banking.outbox;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Carries the trace across the outbox. The publisher runs later on a scheduler thread that knows nothing about
 * the request, so the W3C traceparent is stored in the row and restored when the row is published.
 */
@Component
public class OutboxTracing {

    private static final String TRACEPARENT = "traceparent";

    private final Tracer tracer;
    private final Propagator propagator;

    public OutboxTracing(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        this.tracer = tracer.getIfAvailable(() -> Tracer.NOOP);
        this.propagator = propagator.getIfAvailable(() -> Propagator.NOOP);
    }

    /** traceparent of the current span, or null when there is none. */
    public String currentTraceparent() {
        TraceContext context = tracer.currentTraceContext().context();
        if (context == null) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(context, carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }

    /** A span continuing the event's original trace, or null for a row without a traceparent. */
    public Span startPublishSpan(OutboxEvent event) {
        if (event.traceparent() == null) {
            return null;
        }
        return propagator.extract(Map.of(TRACEPARENT, event.traceparent()), Map::get)
                .name("outbox publish")
                .tag("eventId", event.id().toString())
                .tag("outbox.attempt", String.valueOf(event.attempts() + 1))
                .start();
    }

    /** Makes the span current (the Kafka send becomes its child). null is allowed. */
    public Tracer.SpanInScope makeCurrent(Span span) {
        return span == null ? null : tracer.withSpan(span);
    }
}
