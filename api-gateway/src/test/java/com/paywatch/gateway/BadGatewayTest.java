package com.paywatch.gateway;

import com.paywatch.gateway.support.Downstreams;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;

/** A service that cuts the connection without answering is a 502 with a problem body (not a bare 500). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class BadGatewayTest {

    static final MockWebServer CUTTING = new MockWebServer();

    static {
        CUTTING.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST);
            }
        });
        try {
            CUTTING.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Downstreams.registerTargets(registry);
        registry.add("gateway.targets.notification", () -> "http://localhost:" + CUTTING.getPort());
        Downstreams.registerRedis(registry);
    }

    @AfterAll
    static void stop() throws IOException {
        CUTTING.shutdown();
    }

    @Autowired
    WebTestClient client;

    /** Every request carries an admin token (the gateway refuses anything else); the auth tests build their own requests. */
    @org.junit.jupiter.api.BeforeEach
    void signedIn() {
        client = client.mutate().defaultHeader("Authorization", com.paywatch.gateway.support.TestTokens.bearer(com.paywatch.gateway.support.TestTokens.admin())).build();
    }

    @Test
    void aConnectionCutByTheServiceGives502() {
        client.get().uri("/api/v1/notifications?account=ACC-1").header("X-Correlation-Id", "cut-1").exchange()
                .expectStatus().isEqualTo(502)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.title").isEqualTo("Bad gateway").jsonPath("$.correlationId").isEqualTo("cut-1");
    }
}
