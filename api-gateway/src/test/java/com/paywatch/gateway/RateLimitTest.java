package com.paywatch.gateway;

import com.paywatch.gateway.support.Downstreams;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Tiny, slow-refilling bucket for transfers (burst 3, 1 token per second), so a loop of 8 posts must hit the limit. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"gateway.rate-limit.transfers.replenish-rate=1", "gateway.rate-limit.transfers.burst-capacity=3"})
@AutoConfigureWebTestClient
class RateLimitTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Downstreams.registerTargets(registry);
        Downstreams.registerRedis(registry);
    }

    @Autowired
    WebTestClient client;

    /** Every request carries an admin token (the gateway refuses anything else); the auth tests build their own requests. */
    @org.junit.jupiter.api.BeforeEach
    void signedIn() {
        client = client.mutate().defaultHeader("Authorization", com.paywatch.gateway.support.TestTokens.bearer(com.paywatch.gateway.support.TestTokens.admin())).build();
    }
    @Autowired
    ReactiveStringRedisTemplate redis;

    @BeforeEach
    void clean() throws InterruptedException {
        for (int attempt = 1; ; attempt++) {   // the first Redis command can be slow on a busy machine
            try {
                redis.getConnectionFactory().getReactiveConnection().serverCommands().flushAll().block();
                return;
            } catch (RuntimeException e) {
                if (attempt == 5) {
                    throw e;
                }
                Thread.sleep(500);
            }
        }
    }

    @Test
    void theExcessOfAPostBurstGets429WithAProblemBody() {
        int ok = 0;
        int tooMany = 0;
        for (int i = 0; i < 8; i++) {
            EntityExchangeResult<byte[]> result = client.post().uri("/api/v1/transfers")
                    .contentType(MediaType.APPLICATION_JSON).header("X-Correlation-Id", "burst-" + i)
                    .bodyValue("{}").exchange().expectBody().returnResult();
            int status = result.getStatus().value();
            if (status == 200) {
                ok++;
            } else {
                tooMany++;
                assertThat(status).isEqualTo(429);
                assertThat(result.getResponseHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
                assertThat(result.getResponseHeaders().getFirst("Retry-After")).isEqualTo("1");
                assertThat(result.getResponseHeaders().getFirst("X-Correlation-Id")).isEqualTo("burst-" + i);
                String body = new String(result.getResponseBody());
                assertThat(body).contains("\"status\":429").contains("\"title\":\"Too many requests\"")
                        .contains("\"correlationId\":\"burst-" + i + "\"");
            }
        }
        // the bucket holds 3 (plus at most one refilled token while the loop runs)
        assertThat(ok).isBetween(3, 4);
        assertThat(tooMany).isGreaterThanOrEqualTo(4);
    }

    @Test
    void readsHaveTheirOwnBucketAndAreNotAffectedByTheTransferLimit() {
        for (int i = 0; i < 6; i++) {
            client.post().uri("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();
        }
        client.post().uri("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
                .expectStatus().isEqualTo(429);
        // same client, different route: still allowed
        for (int i = 0; i < 10; i++) {
            client.get().uri("/api/v1/transfers/1").exchange().expectStatus().isOk();
        }
    }
}
