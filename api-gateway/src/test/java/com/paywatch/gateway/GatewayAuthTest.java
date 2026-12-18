package com.paywatch.gateway;

import com.paywatch.gateway.support.Downstreams;
import com.paywatch.gateway.support.TestTokens;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** The gateway refuses requests without a good token, keeps the reconciliation routes for the admin, and cleans X-User-* headers. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayAuthTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Downstreams.registerTargets(registry);
        Downstreams.registerRedis(registry);
    }

    @LocalServerPort
    int port;
    @Autowired
    ReactiveStringRedisTemplate redis;

    @BeforeEach
    void clean() throws InterruptedException {
        while (Downstreams.BANKING.takeRequest(10, TimeUnit.MILLISECONDS) != null) { /* drain */ }
        while (Downstreams.NOTIFICATION.takeRequest(10, TimeUnit.MILLISECONDS) != null) { /* drain */ }
        Downstreams.flushRedis(redis);
    }

    /** No default headers: each test says exactly what it sends. */
    private WebTestClient http() {
        return WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    private static String bearer(String token) {
        return TestTokens.bearer(token);
    }

    // ---- 401 ----

    @Test
    void aRequestWithoutATokenIs401AsProblemDetailAndNothingReachesTheService() {
        int before = Downstreams.BANKING.getRequestCount();
        http().get().uri("/api/v1/customers/1").header("X-Correlation-Id", "no-token-1").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().valueEquals("WWW-Authenticate", "Bearer")
                .expectHeader().valueEquals("X-Correlation-Id", "no-token-1")
                .expectBody().jsonPath("$.status").isEqualTo(401).jsonPath("$.correlationId").isEqualTo("no-token-1");
        assertThat(Downstreams.BANKING.getRequestCount()).isEqualTo(before);
    }

    @Test
    void expiredTamperedAndGarbageTokensAreRefused() {
        int before = Downstreams.BANKING.getRequestCount();
        String valid = TestTokens.customer(5);
        String[] parts = valid.split("\\.");
        // the payload is changed (customer 5 -> 6); the signature is the old one
        String payload = new String(java.util.Base64.getUrlDecoder().decode(parts[1]), java.nio.charset.StandardCharsets.UTF_8)
                .replace("\"customerId\":5", "\"customerId\":6");
        String tampered = parts[0] + "." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "." + parts[2];
        for (String token : new String[]{TestTokens.expired(), tampered, TestTokens.signedWithAnotherSecret(), "garbage", ""}) {
            http().get().uri("/api/v1/customers/1").header("Authorization", bearer(token)).exchange()
                    .expectStatus().isUnauthorized()
                    .expectBody().jsonPath("$.type").isEqualTo("https://paywatch.local/problems/unauthenticated");
        }
        http().get().uri("/api/v1/customers/1").header("Authorization", "Basic YWJjOmRlZg==").exchange()
                .expectStatus().isUnauthorized();
        assertThat(Downstreams.BANKING.getRequestCount()).as("nothing reached banking-service").isEqualTo(before);
    }

    @Test
    void everyProtectedRouteNeedsAToken() {
        for (String path : new String[]{"/api/v1/customers", "/api/v1/accounts/ACC-1", "/api/v1/transfers", "/api/v1/ledger/trial-balance",
                "/api/v1/notifications?account=ACC-1", "/api/v1/reconciliation/runs", "/api/v1/reconciliation/discrepancies"}) {
            http().get().uri(path).exchange().expectStatus().isUnauthorized();
        }
        http().post().uri("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
                .expectStatus().isUnauthorized();
        http().post().uri("/api/v1/reconciliation/run").exchange().expectStatus().isUnauthorized();
    }

    // ---- public paths ----

    @Test
    void loginIsPublicAndGoesToBankingAndActuatorStaysOpen() throws Exception {
        http().post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"username\":\"a\",\"password\":\"b\"}").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.service").isEqualTo("banking")
                .jsonPath("$.path").isEqualTo("/api/v1/auth/login");
        assertThat(Downstreams.BANKING.takeRequest(2, TimeUnit.SECONDS).getPath()).isEqualTo("/api/v1/auth/login");
        http().get().uri("/actuator/health").exchange().expectStatus().isOk();
        // only POST login is public: other paths below /auth still need a token
        http().get().uri("/api/v1/auth/login").exchange().expectStatus().isUnauthorized();
        http().get().uri("/api/v1/auth/other").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void loginHasItsOwnStricterRateLimit() {
        int tooMany = 0;
        for (int i = 0; i < 60; i++) {
            int status = http().post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"username\":\"a\",\"password\":\"b\"}").exchange().returnResult(String.class)
                    .getStatus().value();
            if (status == 429) {
                tooMany++;
            }
        }
        assertThat(tooMany).as("burst is 10 and 5 per second, so 60 quick attempts must hit the limit").isGreaterThan(0);
    }

    // ---- roles ----

    @Test
    void reconciliationRoutesAreForTheAdminOnly() {
        int before = Downstreams.RECONCILIATION.getRequestCount();
        String customer = bearer(TestTokens.customer(7));
        http().post().uri("/api/v1/reconciliation/run").header("Authorization", customer).exchange()
                .expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403).jsonPath("$.correlationId").isNotEmpty();
        http().get().uri("/api/v1/reconciliation/runs").header("Authorization", customer).exchange().expectStatus().isForbidden();
        http().get().uri("/api/v1/reconciliation/discrepancies").header("Authorization", customer).exchange().expectStatus().isForbidden();
        assertThat(Downstreams.RECONCILIATION.getRequestCount()).isEqualTo(before);

        String admin = bearer(TestTokens.admin());
        http().post().uri("/api/v1/reconciliation/run").header("Authorization", admin).exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.service").isEqualTo("reconciliation");
        http().get().uri("/api/v1/reconciliation/runs").header("Authorization", admin).exchange().expectStatus().isOk();
    }

    @Test
    void aCustomerPassesOnBankingAndNotificationRoutes() throws Exception {
        String token = TestTokens.customer(7);
        http().get().uri("/api/v1/customers/7/accounts").header("Authorization", bearer(token)).exchange().expectStatus().isOk();
        RecordedRequest seen = Downstreams.BANKING.takeRequest(2, TimeUnit.SECONDS);
        assertThat(seen.getHeader("Authorization")).isEqualTo("Bearer " + token);   // forwarded unchanged
        http().get().uri("/api/v1/notifications?account=ACC-1").header("Authorization", bearer(token)).exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.service").isEqualTo("notification");
    }

    // ---- X-User-* ----

    @Test
    void clientSentUserHeadersAreRemovedAndTheRealOnesAreAdded() throws Exception {
        http().get().uri("/api/v1/customers/7").header("Authorization", bearer(TestTokens.customer(7)))
                .header("X-User-Role", "ADMIN").header("x-user-id", "999").header("X-User-Customer-Id", "1")
                .header("X-User-Extra", "spoof")
                .exchange().expectStatus().isOk();
        RecordedRequest seen = Downstreams.BANKING.takeRequest(2, TimeUnit.SECONDS);
        assertThat(seen.getHeaders().values("X-User-Role")).containsExactly("CUSTOMER");
        assertThat(seen.getHeaders().values("X-User-Id")).containsExactly("7");
        assertThat(seen.getHeaders().values("X-User-Customer-Id")).containsExactly("7");
        assertThat(seen.getHeader("X-User-Extra")).isNull();

        // the admin has no customer id: a spoofed one is removed and nothing replaces it
        http().get().uri("/api/v1/customers").header("Authorization", bearer(TestTokens.admin()))
                .header("X-User-Customer-Id", "7").exchange().expectStatus().isOk();
        RecordedRequest admin = Downstreams.BANKING.takeRequest(2, TimeUnit.SECONDS);
        assertThat(admin.getHeader("X-User-Role")).isEqualTo("ADMIN");
        assertThat(admin.getHeader("X-User-Customer-Id")).isNull();
    }

    @Test
    void spoofedUserHeadersAreAlsoRemovedFromTheLoginRequest() throws Exception {
        http().post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header("X-User-Role", "ADMIN").bodyValue("{\"username\":\"a\",\"password\":\"b\"}").exchange().expectStatus().isOk();
        assertThat(Downstreams.BANKING.takeRequest(2, TimeUnit.SECONDS).getHeader("X-User-Role")).isNull();
    }

    // ---- CORS ----

    @Test
    void theBrowserMayAskToSendAuthorizationAndSeesTheCorsHeadersOnA401() {
        http().options().uri("/api/v1/customers/1")
                .header("Origin", "http://localhost:3001").header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization")
                .exchange().expectStatus().isOk()
                .expectHeader().value("Access-Control-Allow-Headers", v -> assertThat(v.toLowerCase()).contains("authorization"));
        // without the CORS headers the browser could not read the 401 and the UI could not react to it
        http().get().uri("/api/v1/customers/1").header("Origin", "http://localhost:3001").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals("Access-Control-Allow-Origin", "http://localhost:3001");
    }
}
