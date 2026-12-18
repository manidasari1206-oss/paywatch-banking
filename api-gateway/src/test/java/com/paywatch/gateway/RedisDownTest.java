package com.paywatch.gateway;

import com.paywatch.gateway.support.Downstreams;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Redis is not there (nothing listens on port 1). The rate limiter fails open: requests still go through. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.data.redis.host=localhost", "spring.data.redis.port=1",
                "gateway.rate-limit.transfers.replenish-rate=1", "gateway.rate-limit.transfers.burst-capacity=1"})
@AutoConfigureWebTestClient
class RedisDownTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Downstreams.registerTargets(registry);
    }

    @Autowired
    WebTestClient client;

    /** Every request carries an admin token (the gateway refuses anything else); the auth tests build their own requests. */
    @org.junit.jupiter.api.BeforeEach
    void signedIn() {
        client = client.mutate().defaultHeader("Authorization", com.paywatch.gateway.support.TestTokens.bearer(com.paywatch.gateway.support.TestTokens.admin())).build();
    }
    @Autowired
    MeterRegistry meters;

    @Test
    void requestsAreNotRejectedWhenRedisIsDown() {
        // with a bucket of 1 and a working Redis the second and third call would be 429
        for (int i = 0; i < 4; i++) {
            client.post().uri("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
                    .expectStatus().isOk();
        }
        client.get().uri("/api/v1/customers/1").exchange().expectStatus().isOk();
        assertThat(meters.get("gateway.ratelimit.redis.unavailable").counter().count()).isGreaterThanOrEqualTo(5);
    }

    @Test
    void healthStaysUp() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }
}
