package com.paywatch.gateway;

import com.paywatch.gateway.support.Downstreams;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/** banking-service is not there (nothing listens on port 1): the circuit breaker fallback answers 503. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"gateway.rate-limit.reads.replenish-rate=1000", "gateway.rate-limit.reads.burst-capacity=1000",
                "gateway.rate-limit.transfers.replenish-rate=1000", "gateway.rate-limit.transfers.burst-capacity=1000"})
@AutoConfigureWebTestClient
class BankingDownTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Downstreams.registerTargets(registry);
        registry.add("gateway.targets.banking", () -> "http://localhost:1");
        Downstreams.registerRedis(registry);
    }

    @Autowired
    WebTestClient client;

    /** Every request carries an admin token (the gateway refuses anything else); the auth tests build their own requests. */
    @org.junit.jupiter.api.BeforeEach
    void signedIn() {
        client = client.mutate().defaultHeader("Authorization", com.paywatch.gateway.support.TestTokens.bearer(com.paywatch.gateway.support.TestTokens.admin())).build();
    }

    @Test
    void bankingDownGives503ProblemDetailWithCorrelationId() {
        client.post().uri("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON)
                .header("X-Correlation-Id", "down-1").bodyValue("{}").exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().valueEquals("X-Correlation-Id", "down-1")
                .expectHeader().exists("Retry-After")
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.title").isEqualTo("Banking service unavailable")
                .jsonPath("$.instance").isEqualTo("/api/v1/transfers")
                .jsonPath("$.correlationId").isEqualTo("down-1");
    }

    @Test
    void theOtherServicesKeepWorkingWhileBankingIsDown() {
        client.get().uri("/api/v1/notifications").exchange().expectStatus().isOk();
        client.get().uri("/api/v1/reconciliation/runs").exchange().expectStatus().isOk();
    }

    @Test
    void afterEnoughFailuresTheBreakerOpensAndAnswersWithoutTryingBanking() {
        for (int i = 0; i < 8; i++) {
            client.get().uri("/api/v1/customers/1").exchange().expectStatus().isEqualTo(503);
        }
        // the breaker is open now; still the same clean 503
        client.get().uri("/api/v1/customers/1").exchange()
                .expectStatus().isEqualTo(503).expectBody().jsonPath("$.service").isEqualTo("banking-service");
    }
}
