package com.paywatch.gateway.problem;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.reactive.ServerHttpResponse;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/** The RFC 7807 bodies the gateway itself produces (same shape as banking-service's: type, title, status, detail, correlationId). */
public final class GatewayProblems {

    private static final String TYPE_BASE = "https://paywatch.local/problems/";

    private GatewayProblems() {
    }

    public static ProblemDetail problem(HttpStatus status, String title, String slug, String detail, String correlationId) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(title);
        pd.setType(URI.create(TYPE_BASE + slug));
        pd.setProperty("correlationId", correlationId);
        return pd;
    }

    /** Writes the body and completes the response. The status must already be set. */
    public static Mono<Void> write(ServerHttpResponse response, ObjectMapper mapper, ProblemDetail pd) {
        byte[] json;
        try {
            json = mapper.writeValueAsBytes(pd);
        } catch (JsonProcessingException e) {
            return response.setComplete();
        }
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        DataBuffer buffer = response.bufferFactory().wrap(json);
        return response.writeWith(Mono.just(buffer));
    }
}
