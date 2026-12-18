package com.paywatch.gateway;

import com.paywatch.gateway.support.Downstreams;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.net.URI;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class GatewayRoutesTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Downstreams.registerTargets(registry);
        Downstreams.registerRedis(registry);
    }

    @LocalServerPort
    int port;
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
        // requests recorded by earlier tests must not be mistaken for this test's request
        while (Downstreams.BANKING.takeRequest(10, TimeUnit.MILLISECONDS) != null) { /* drain */ }
        // rate limit counters from other tests must not leak in. The first Redis command of a new connection can
        // exceed the 500 ms timeout on a busy machine, so try a few times.
        for (int attempt = 1; ; attempt++) {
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

    /** A client bound to the real port. The auto-configured one is not enough for CORS: its Host/Origin check sees a malformed origin. */
    private WebTestClient realClient() {
        return WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    // ---- routes ----

    @Test
    void bankingPathsGoToBankingService() {
        for (String path : new String[]{"/api/v1/customers/1", "/api/v1/accounts/ACC-1", "/api/v1/accounts/ACC-1/statement",
                "/api/v1/transfers/7", "/api/v1/ledger/trial-balance"}) {
            client.get().uri(path).exchange()
                    .expectStatus().isOk()
                    .expectBody().jsonPath("$.service").isEqualTo("banking").jsonPath("$.path").isEqualTo(path);
        }
    }

    @Test
    void depositAndTransferPostsGoToBankingServiceWithTheirBody() throws Exception {
        client.post().uri("/api/v1/accounts/ACC-1/deposits").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"amount\":10}").exchange().expectStatus().isOk();
        RecordedRequest deposit = Downstreams.BANKING.takeRequest(2, TimeUnit.SECONDS);
        assertThat(deposit.getPath()).isEqualTo("/api/v1/accounts/ACC-1/deposits");
        assertThat(deposit.getBody().readUtf8()).isEqualTo("{\"amount\":10}");

        client.post().uri("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"amount\":5}").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.service").isEqualTo("banking");
        assertThat(Downstreams.BANKING.takeRequest(2, TimeUnit.SECONDS).getPath()).isEqualTo("/api/v1/transfers");
    }

    @Test
    void notificationPathGoesToNotificationService() {
        client.get().uri("/api/v1/notifications?status=SENT").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.service").isEqualTo("notification")
                .jsonPath("$.path").isEqualTo("/api/v1/notifications?status=SENT");
    }

    @Test
    void thePublicReconciliationPathsGoToReconciliationService() {
        client.post().uri("/api/v1/reconciliation/run").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.service").isEqualTo("reconciliation");
        client.get().uri("/api/v1/reconciliation/runs").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.service").isEqualTo("reconciliation");
        client.get().uri("/api/v1/reconciliation/discrepancies?status=OPEN").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.service").isEqualTo("reconciliation");
    }

    // ---- the internal banking endpoints must not be reachable ----

    @Test
    void bankingInternalReconciliationEndpointsAreNotExposed() {
        int before = Downstreams.BANKING.getRequestCount();
        for (String path : new String[]{"/api/v1/reconciliation/ledger-summary", "/api/v1/reconciliation/transfers",
                "/api/v1/reconciliation/transfers?fromId=1", "/api/v1/reconciliation", "/api/v1/reconciliation/",
                "/api/v1/reconciliation/runs/%2e%2e/transfers", "/api/v1/reconciliation/run/transfers"}) {
            client.get().uri(URI.create(path)).exchange()
                    .expectStatus().isNotFound()
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .expectBody().jsonPath("$.status").isEqualTo(404).jsonPath("$.correlationId").isNotEmpty();
        }
        assertThat(Downstreams.BANKING.getRequestCount()).as("nothing reached banking-service").isEqualTo(before);
    }

    @Test
    void unknownPathIs404AsProblemDetail() {
        client.get().uri("/nothing/here").exchange()
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.type").isEqualTo("https://paywatch.local/problems/no-such-route");
    }

    // ---- correlation id and headers ----

    @Test
    void aCorrelationIdIsCreatedForwardedAndReturned() throws Exception {
        String returned = client.get().uri("/api/v1/customers/1").exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseHeaders().getFirst("X-Correlation-Id");
        assertThat(returned).matches("[0-9a-f-]{36}");
        RecordedRequest seen = lastBankingRequest();
        assertThat(seen.getHeader("X-Correlation-Id")).isEqualTo(returned);
    }

    @Test
    void aCorrelationIdFromTheClientIsKept() throws Exception {
        client.get().uri("/api/v1/customers/1").header("X-Correlation-Id", "my-id-42").exchange()
                .expectStatus().isOk().expectHeader().valueEquals("X-Correlation-Id", "my-id-42");
        assertThat(lastBankingRequest().getHeader("X-Correlation-Id")).isEqualTo("my-id-42");
    }

    @Test
    void anUnsafeCorrelationIdIsReplaced() {
        String returned = client.get().uri("/api/v1/customers/1").header("X-Correlation-Id", "bad id <script>").exchange()
                .returnResult(String.class).getResponseHeaders().getFirst("X-Correlation-Id");
        assertThat(returned).matches("[0-9a-f-]{36}");
    }

    @Test
    void idempotencyKeyAndOtherHeadersArriveUntouched() throws Exception {
        String token = com.paywatch.gateway.support.TestTokens.customer(7);   // a client without the default admin header
        realClient().post().uri("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "key-123").header("X-Custom", "hello").header("Authorization", "Bearer " + token)
                .bodyValue("{}").exchange().expectStatus().isOk();
        RecordedRequest seen = lastBankingRequest();
        assertThat(seen.getHeader("Idempotency-Key")).isEqualTo("key-123");
        assertThat(seen.getHeader("X-Custom")).isEqualTo("hello");
        assertThat(seen.getHeader("Authorization")).isEqualTo("Bearer " + token);   // forwarded unchanged: banking checks it again
    }

    @Test
    void correlationIdIsAlsoOnErrorsFromTheGateway() {
        client.get().uri("/nothing/here").header("X-Correlation-Id", "err-1").exchange()
                .expectHeader().valueEquals("X-Correlation-Id", "err-1")
                .expectBody().jsonPath("$.correlationId").isEqualTo("err-1");
    }

    @Test
    void theNewReadOnlyListEndpointsAreRoutedToBanking() {
        for (String path : new String[]{"/api/v1/customers", "/api/v1/customers/3/accounts", "/api/v1/transfers"}) {
            String uri = path + (path.endsWith("transfers") ? "?account=ACC-1&status=COMPLETED" : "");
            client.get().uri(uri).exchange()
                    .expectStatus().isOk()
                    .expectBody().jsonPath("$.service").isEqualTo("banking").jsonPath("$.path").isEqualTo(uri);
        }
    }

    // ---- CORS ----

    @Test
    void theBrowserMayReadTheReplayRetryAfterAndCorrelationHeaders() {
        realClient().get().uri("/api/v1/customers/1")
                .header("Authorization", com.paywatch.gateway.support.TestTokens.bearer(com.paywatch.gateway.support.TestTokens.admin()))
                .header("Origin", "http://localhost:3001")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().value("Access-Control-Expose-Headers", v -> assertThat(v)
                        .contains("Idempotent-Replay").contains("Retry-After").contains("X-Correlation-Id"));
    }

    @Test
    void corsPreflightIsAnsweredForTheUiOrigins() {
        for (String origin : new String[]{"http://localhost:5173", "http://localhost:3001"}) {
            realClient().options().uri("/api/v1/transfers")
                    .header("Origin", origin)
                    .header("Access-Control-Request-Method", "POST")
                    .header("Access-Control-Request-Headers", "content-type,idempotency-key,x-correlation-id")
                    .exchange()
                    .expectStatus().isOk()
                    .expectHeader().valueEquals("Access-Control-Allow-Origin", origin);
        }
    }

    @Test
    void corsPreflightFromAnotherOriginIsRejected() {
        realClient().options().uri("/api/v1/transfers")
                .header("Origin", "http://evil.example")
                .header("Access-Control-Request-Method", "POST")
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void actuatorHealthIsUpEvenWithoutAnyService() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    private static RecordedRequest lastBankingRequest() throws InterruptedException {
        RecordedRequest last = null;
        RecordedRequest next;
        while ((next = Downstreams.BANKING.takeRequest(300, TimeUnit.MILLISECONDS)) != null) {
            last = next;
        }
        return last;
    }
}
