package com.paywatch.gateway.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.gateway.filter.CorrelationIdWebFilter;
import com.paywatch.gateway.problem.GatewayProblems;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.util.concurrent.TimeoutException;

/**
 * Every error the gateway itself produces (no route = 404, service not reachable = 503, connection cut = 502, no answer in time = 504)
 * leaves as an RFC 7807 body with the correlationId, like the services' own errors.
 */
@Component
@Order(-2)   // before Spring Boot's default error handler (-1)
public class ProblemDetailErrorHandler implements WebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailErrorHandler.class);

    private final ObjectMapper mapper;

    public ProblemDetailErrorHandler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(ex);
        }
        String id = exchange.getAttribute(CorrelationIdWebFilter.ATTRIBUTE);
        HttpStatus status;
        String title;
        String slug;
        String detail;
        if (ex instanceof ResponseStatusException rse) {
            HttpStatusCode code = rse.getStatusCode();
            status = HttpStatus.resolve(code.value()) == null ? HttpStatus.INTERNAL_SERVER_ERROR : HttpStatus.resolve(code.value());
            title = status.getReasonPhrase();
            slug = status == HttpStatus.NOT_FOUND ? "no-such-route" : "gateway-error";
            detail = status == HttpStatus.NOT_FOUND ? "The gateway has no route for this request." : String.valueOf(rse.getReason());
        } else if (hasCause(ex, ConnectException.class)) {
            status = HttpStatus.SERVICE_UNAVAILABLE;
            title = "Service unavailable";
            slug = "service-unavailable";
            detail = "The service behind this route could not be reached.";
        } else if (hasCause(ex, java.net.SocketException.class) || hasCause(ex, reactor.netty.http.client.PrematureCloseException.class)) {
            status = HttpStatus.BAD_GATEWAY;   // the service closed the connection in the middle of the request
            title = "Bad gateway";
            slug = "bad-gateway";
            detail = "The service behind this route closed the connection before it answered.";
        } else if (hasCause(ex, TimeoutException.class) || hasCause(ex, io.netty.handler.timeout.TimeoutException.class)
                || hasCause(ex, io.netty.channel.ConnectTimeoutException.class)) {
            status = HttpStatus.GATEWAY_TIMEOUT;
            title = "Gateway timeout";
            slug = "gateway-timeout";
            detail = "The service behind this route did not answer in time.";
        } else {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
            title = "Gateway error";
            slug = "gateway-error";
            detail = "Unexpected gateway error. Quote the correlationId when reporting.";
        }
        if (status.is5xxServerError()) {
            MDC.put("correlationId", id);
            try {
                log.warn("event=GATEWAY_ERROR status={} path={} error={}", status.value(),
                        exchange.getRequest().getURI().getRawPath(), ex.getClass().getSimpleName() + ": " + ex.getMessage());
            } finally {
                MDC.remove("correlationId");
            }
        }
        ProblemDetail pd = GatewayProblems.problem(status, title, slug, detail, id);
        exchange.getResponse().setStatusCode(status);
        return GatewayProblems.write(exchange.getResponse(), mapper, pd);
    }

    private static boolean hasCause(Throwable ex, Class<? extends Throwable> type) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }
}
