package com.paywatch.gateway.web;

import com.paywatch.gateway.filter.CorrelationIdWebFilter;
import com.paywatch.gateway.problem.GatewayProblems;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;

/** Where the banking circuit breaker sends a request it could not deliver (forward:/fallback/banking). */
@RestController
public class FallbackController {

    private static final Logger log = LoggerFactory.getLogger(FallbackController.class);

    @RequestMapping("/fallback/banking")
    public Mono<ResponseEntity<ProblemDetail>> banking(ServerWebExchange exchange) {
        String id = exchange.getAttribute(CorrelationIdWebFilter.ATTRIBUTE);
        // the request was forwarded to /fallback/banking; the client should see the path it asked for
        String path = exchange.getAttributeOrDefault(CorrelationIdWebFilter.ORIGINAL_PATH, "/fallback/banking");
        MDC.put("correlationId", id);   // set and removed inside this one call, so no thread hopping to worry about
        try {
            log.warn("event=GATEWAY_FALLBACK service=banking-service method={} path={}",
                    exchange.getRequest().getMethod(), path);
        } finally {
            MDC.remove("correlationId");
        }
        ProblemDetail pd = GatewayProblems.problem(HttpStatus.SERVICE_UNAVAILABLE, "Banking service unavailable",
                "service-unavailable", "banking-service did not answer. The request may or may not have been processed: "
                        + "for a transfer, retry with the SAME Idempotency-Key.", id);
        pd.setInstance(URI.create(path));
        pd.setProperty("service", "banking-service");
        return Mono.just(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header("Retry-After", "10")
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd));
    }
}
