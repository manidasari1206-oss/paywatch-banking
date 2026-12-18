package com.paywatch.gateway.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.gateway.filter.CorrelationIdWebFilter;
import com.paywatch.gateway.problem.GatewayProblems;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Locale;

/**
 * Runs for every request that matched a route, before the rate limiter:
 *  - public paths pass: POST /api/v1/auth/login, /actuator/**, /fallback/**, and CORS preflight;
 *  - everything else needs a valid Bearer token, otherwise 401 (problem+json, with X-Correlation-Id as always);
 *  - the reconciliation routes are for the ADMIN only (403 for a CUSTOMER);
 *  - X-User-* headers sent by the client are always removed; for a valid token the real ones are added.
 * The Authorization header itself is forwarded unchanged: banking-service verifies the token again.
 * It is a GlobalFilter (not a WebFilter) so the CORS headers are already on the response when it answers 401/403:
 * the browser can then read the error instead of reporting a CORS failure.
 */
@Component
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthGlobalFilter.class);
    static final String LOGIN_PATH = "/api/v1/auth/login";
    static final String RECONCILIATION_PREFIX = "/api/v1/reconciliation/";

    private final TokenVerifier verifier;
    private final ObjectMapper mapper;

    public JwtAuthGlobalFilter(TokenVerifier verifier, ObjectMapper mapper) {
        this.verifier = verifier;
        this.mapper = mapper;
    }

    /** Before the rate limiter (route filters start at order 1), so bad tokens do not use up Redis. */
    @Override
    public int getOrder() {
        return -100;
    }

    static boolean isPublic(HttpMethod method, String path) {
        return HttpMethod.OPTIONS.equals(method)
                || (HttpMethod.POST.equals(method) && path.equals(LOGIN_PATH))
                || path.startsWith("/actuator")
                || path.startsWith("/fallback/");
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getRawPath();
        if (isPublic(request.getMethod(), path)) {
            return chain.filter(withUserHeaders(exchange, null));
        }

        String header = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() <= 7 || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return reject(exchange, path, HttpStatus.UNAUTHORIZED, "missing_token", "-",
                    "Authentication required: send Authorization: Bearer <token>.");
        }
        TokenVerifier.Caller caller;
        try {
            caller = verifier.verify(header.substring(7).trim());
        } catch (TokenVerifier.InvalidTokenException e) {
            return reject(exchange, path, HttpStatus.UNAUTHORIZED, e.reason(), "-", "expired".equals(e.reason())
                    ? "The token has expired. Sign in again." : "The token is not valid. Sign in again.");
        }
        if (path.startsWith(RECONCILIATION_PREFIX) && !caller.isAdmin()) {
            return reject(exchange, path, HttpStatus.FORBIDDEN, "admin_only", caller.userId() + " " + caller.role(),
                    "Only an administrator may use this.");
        }
        return chain.filter(withUserHeaders(exchange, caller));
    }

    /** Removes every X-User-* header the client sent, then adds the real ones (none for a public request). */
    private static ServerWebExchange withUserHeaders(ServerWebExchange exchange, TokenVerifier.Caller caller) {
        ServerHttpRequest request = exchange.getRequest().mutate().headers(h -> {
            h.keySet().removeIf(name -> name.toLowerCase(Locale.ROOT).startsWith("x-user-"));
            if (caller != null) {
                h.set("X-User-Id", caller.userId());
                h.set("X-User-Role", caller.role());
                if (caller.customerId() != null) {
                    h.set("X-User-Customer-Id", String.valueOf(caller.customerId()));
                }
            }
        }).build();
        return exchange.mutate().request(request).build();
    }

    private Mono<Void> reject(ServerWebExchange exchange, String path, HttpStatus status, String reason, String who,
                              String detail) {
        String id = exchange.getAttribute(CorrelationIdWebFilter.ATTRIBUTE);
        MDC.put("correlationId", id);   // set and removed inside this one call, so no thread hopping to worry about
        try {
            log.warn("event=GATEWAY_AUTH_REJECTED status={} path={} reason={} caller={}", status.value(), path, reason, who);
        } finally {
            MDC.remove("correlationId");
        }
        boolean forbidden = status == HttpStatus.FORBIDDEN;
        ProblemDetail pd = GatewayProblems.problem(status, forbidden ? "Access denied" : "Authentication required",
                forbidden ? "access-denied" : "unauthenticated", detail, id);
        exchange.getResponse().setStatusCode(status);
        if (!forbidden) {
            exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        return GatewayProblems.write(exchange.getResponse(), mapper, pd);
    }
}
