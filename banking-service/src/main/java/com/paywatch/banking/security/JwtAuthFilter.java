package com.paywatch.banking.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.banking.common.CorrelationId;
import com.paywatch.banking.exception.Problems;
import com.paywatch.banking.exception.RejectReason;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Every request needs a valid Bearer token unless its path is on the short public list below.
 * Deny by default: a path that is not on the list is protected, whatever it looks like.
 * (Not full Spring Security: one filter and one request-scoped AuthContext are enough for this service.)
 */
@Component
@Order(-50)   // after Spring's request-context filter (-105, needed for the request scope), before the rest
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthFilter.class);
    private static final String LOGIN_PATH = "/api/v1/auth/login";

    private final JwtService jwt;
    private final AuthContext context;
    private final ObjectMapper mapper;

    public JwtAuthFilter(JwtService jwt, AuthContext context, ObjectMapper mapper) {
        this.jwt = jwt;
        this.context = context;
        this.mapper = mapper;
    }

    /**
     * Public: login, actuator, swagger/openapi, and banking's INTERNAL endpoints used by reconciliation-service.
     * The internal ones are not routed by the gateway; they are unauthenticated and rely on network isolation
     * (known limitation, see docs/security.md).
     */
    static boolean isPublic(String path) {
        return path.equals(LOGIN_PATH)
                || path.startsWith("/actuator")
                || path.startsWith("/swagger-ui")
                || path.startsWith("/v3/api-docs")
                || path.startsWith("/api/v1/reconciliation/");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return isPublic(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7) || header.length() <= 7) {
            reject(response, path, "missing_token", "Authentication required: send Authorization: Bearer <token>.");
            return;
        }
        AuthUser user;
        try {
            user = jwt.verify(header.substring(7).trim());
        } catch (InvalidTokenException e) {
            boolean expired = "expired".equals(e.reason());
            reject(response, path, e.reason(), expired ? "The token has expired. Sign in again."
                    : "The token is not valid. Sign in again.");
            return;
        }
        context.set(user, path);
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, String path, String reason, String detail) throws IOException {
        log.warn("event=ACCESS_DENIED userId=- role=- path={} reason={}", path, reason);
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(RejectReason.UNAUTHENTICATED.status(), detail);
        pd.setTitle(RejectReason.UNAUTHENTICATED.title());
        pd.setType(Problems.type("unauthenticated"));
        pd.setProperty("reason", RejectReason.UNAUTHENTICATED.name());
        pd.setProperty("correlationId", CorrelationId.current());
        response.setStatus(RejectReason.UNAUTHENTICATED.status().value());
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), pd);
    }
}
