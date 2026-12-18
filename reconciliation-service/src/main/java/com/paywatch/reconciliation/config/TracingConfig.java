package com.paywatch.reconciliation.config;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.tracing.exporter.SpanExportingPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/** Small adjustments to what the auto-configured tracing records. */
@Configuration
public class TracingConfig {

    /** Puts our correlationId on the server span, so a request can be searched in Jaeger by the id in the logs. */
    @Bean
    public ObservationFilter correlationIdOnServerSpan() {
        return context -> {
            if (context instanceof ServerRequestObservationContext server && server.getResponse() != null) {
                // CorrelationIdFilter wraps the observation and has already set this response header
                String id = server.getResponse().getHeader("X-Correlation-Id");
                if (id != null) {
                    context.addHighCardinalityKeyValue(KeyValue.of("correlationId", id));
                }
            }
            return context;
        };
    }

    /** Prometheus scrapes and health checks would bury the real traces. Their metrics are still recorded. */
    @Bean
    public SpanExportingPredicate noActuatorSpans() {
        return span -> {
            String uri = span.getTags().get("uri");
            return uri == null || !uri.startsWith("/actuator");
        };
    }
}
