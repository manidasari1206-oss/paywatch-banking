package com.paywatch.gateway.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.gateway.problem.GatewayProblems;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The outermost filter, so it also sees requests that match no route (404):
 *  - reads or creates X-Correlation-Id, forwards it to the service and returns it to the client;
 *  - turns the empty 429 of the rate limiter into a ProblemDetail body;
 *  - writes one GATEWAY_REQUEST log line per request.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdWebFilter implements WebFilter {

    public static final String HEADER = "X-Correlation-Id";
    public static final String ATTRIBUTE = "paywatch.correlationId";
    /** The path the client asked for; the circuit breaker forwards the request internally to /fallback/... */
    public static final String ORIGINAL_PATH = "paywatch.originalPath";
    // Only accept simple ids from clients, so nobody can inject fake log lines through the header
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Logger log = LoggerFactory.getLogger(CorrelationIdWebFilter.class);

    private final ObjectMapper mapper;

    public CorrelationIdWebFilter(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(HEADER);
        String id = incoming != null && SAFE_ID.matcher(incoming).matches() ? incoming : UUID.randomUUID().toString();
        exchange.getAttributes().put(ATTRIBUTE, id);
        exchange.getAttributes().put(ORIGINAL_PATH, exchange.getRequest().getURI().getRawPath());

        ServerHttpRequest request = exchange.getRequest().mutate().headers(h -> h.set(HEADER, id)).build();
        ServerHttpResponse response = new ProblemOn429Response(exchange.getResponse(), id);
        // Just before the headers go out, so it also replaces the (identical) header the service sent back
        response.beforeCommit(() -> {
            response.getHeaders().set(HEADER, id);
            return Mono.empty();
        });

        long start = System.nanoTime();
        ServerWebExchange mutated = exchange.mutate().request(request).response(response).build();
        return chain.filter(mutated).doFinally(signal -> logRequest(mutated, response, id, start));
    }

    private void logRequest(ServerWebExchange exchange, ServerHttpResponse response, String id, long start) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String path = exchange.getRequest().getURI().getRawPath();
        int status = response.getStatusCode() == null ? 0 : response.getStatusCode().value();
        long ms = (System.nanoTime() - start) / 1_000_000;
        boolean noise = path.startsWith("/actuator");
        MDC.put("correlationId", id);   // set and removed in this one call: there is no thread hopping inside it
        try {
            String line = "event=GATEWAY_REQUEST route=" + (route == null ? "-" : route.getId())
                    + " method=" + exchange.getRequest().getMethod() + " path=" + path + " status=" + status
                    + " durationMs=" + ms;
            if (noise) {
                log.debug(line);
            } else {
                log.info(line);
            }
        } finally {
            MDC.remove("correlationId");
        }
    }

    /** The rate limiter ends the request with an empty 429; this gives it a body. */
    private final class ProblemOn429Response extends ServerHttpResponseDecorator {

        private final String correlationId;

        ProblemOn429Response(ServerHttpResponse delegate, String correlationId) {
            super(delegate);
            this.correlationId = correlationId;
        }

        @Override
        public Mono<Void> setComplete() {
            if (HttpStatus.TOO_MANY_REQUESTS.equals(getStatusCode()) && !isCommitted()
                    && getHeaders().getContentType() == null) {
                getHeaders().set("Retry-After", "1");
                ProblemDetail pd = GatewayProblems.problem(HttpStatus.TOO_MANY_REQUESTS, "Too many requests",
                        "too-many-requests", "Rate limit exceeded for this client. Retry shortly.", correlationId);
                return GatewayProblems.write(getDelegate(), mapper, pd);
            }
            return super.setComplete();
        }
    }
}
