package com.paywatch.gateway.support;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;

import java.io.IOException;

/** Stand-ins for the three services and a real Redis, started once for the whole test run. */
public final class Downstreams {

    public static final MockWebServer BANKING = start("banking");
    public static final MockWebServer NOTIFICATION = start("notification");
    public static final MockWebServer RECONCILIATION = start("reconciliation");
    public static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    static {
        REDIS.start();
    }

    private Downstreams() {
    }

    private static MockWebServer start(String name) {
        MockWebServer server = new MockWebServer();
        // Answers every request with a small JSON body that says who answered
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("{\"service\":\"" + name + "\",\"path\":\"" + request.getPath() + "\"}");
            }
        });
        try {
            server.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return server;
    }

    public static void registerTargets(DynamicPropertyRegistry registry) {
        registry.add("gateway.targets.banking", () -> "http://localhost:" + BANKING.getPort());
        registry.add("gateway.targets.notification", () -> "http://localhost:" + NOTIFICATION.getPort());
        registry.add("gateway.targets.reconciliation", () -> "http://localhost:" + RECONCILIATION.getPort());
        registry.add("paywatch.jwt.secret", () -> TestTokens.SECRET);
    }

    /** Empties Redis (rate-limit counters). The first command of a new connection can exceed the 500 ms timeout, so it retries. */
    public static void flushRedis(org.springframework.data.redis.core.ReactiveStringRedisTemplate redis) throws InterruptedException {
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

    public static void registerRedis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }
}
