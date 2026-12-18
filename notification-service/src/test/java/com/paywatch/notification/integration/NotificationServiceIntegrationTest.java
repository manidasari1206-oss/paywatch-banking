package com.paywatch.notification.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.notification.consumer.TransferCompletedListener;
import com.paywatch.notification.consumer.TransferEventHandler;
import com.paywatch.notification.consumer.Topics;
import com.paywatch.notification.domain.Notification;
import com.paywatch.notification.domain.NotificationStatus;
import com.paywatch.notification.domain.NotificationType;
import com.paywatch.notification.ratelimit.NotificationRateLimiter;
import com.paywatch.notification.repository.NotificationRepository;
import com.paywatch.notification.repository.ProcessedEventRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * One Spring context, one Postgres, one Kafka. Everything runs in a single class on purpose: two cached contexts
 * would both join the consumer group and split the partitions between them.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability(tracing = false)   // Spring Boot tests switch metric exporters off by default; /actuator/prometheus needs this
@ExtendWith(OutputCaptureExtension.class)
class NotificationServiceIntegrationTest {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.8.0");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    static {
        POSTGRES.start();
        KAFKA.start();
        REDIS.start();
    }

    /** A clock the tests can pin to a given minute and move forward; null = real time. */
    static class MutableClock extends Clock {
        private volatile Instant fixed;

        void set(Instant instant) {
            fixed = instant;
        }

        @Override
        public Instant instant() {
            Instant f = fixed;
            return f != null ? f : Instant.now();
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @TestConfiguration
    static class TestClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock();
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("notification.retry.backoff-ms", () -> "300");   // same 3 retries, just faster than 1 s
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("notification.rate-limit.max-per-minute", () -> "3");
    }

    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    NotificationRepository notifications;
    @Autowired
    ProcessedEventRepository processedEvents;
    @Autowired
    KafkaListenerEndpointRegistry registry;
    @Autowired
    MeterRegistry metrics;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Value("${spring.kafka.consumer.group-id}")
    String groupId;
    @Autowired
    MutableClock clock;
    @Autowired
    StringRedisTemplate redis;
    @SpyBean
    TransferEventHandler handler;   // real behaviour unless a test stubs it

    @AfterEach
    void reset() {
        Mockito.reset(handler);
        clock.set(null);
    }

    // (a)
    @Test
    void oneEventCreatesExactlyTwoNotifications() throws Exception {
        String from = account(), to = account();
        UUID eventId = UUID.randomUUID();

        publish(from, eventId, from, to, "12.34");
        awaitProcessed(eventId);

        List<Notification> saved = notifications.findByEvent(eventId);
        assertThat(saved).hasSize(2);
        Notification debit = saved.stream().filter(n -> n.type() == NotificationType.DEBIT).findFirst().orElseThrow();
        Notification credit = saved.stream().filter(n -> n.type() == NotificationType.CREDIT).findFirst().orElseThrow();
        assertThat(debit.recipientAccount()).isEqualTo(from);
        assertThat(credit.recipientAccount()).isEqualTo(to);
        assertThat(debit.message()).contains("12.34 USD").contains(to);
        assertThat(credit.message()).contains("12.34 USD").contains(from);
        assertThat(saved).allSatisfy(n -> {
            assertThat(n.status()).isEqualTo(NotificationStatus.SENT);
            assertThat(n.channel()).isEqualTo("LOG");
        });
        awaitNoLag();   // and the offset was committed after the DB commit
    }

    // (b)
    @Test
    void theSameEventPublishedTwiceStillGivesTwoNotifications() throws Exception {
        String from = account(), to = account();
        UUID eventId = UUID.randomUUID();
        double duplicatesBefore = duplicates();

        publish(from, eventId, from, to, "5.00");
        publish(from, eventId, from, to, "5.00");   // exactly the same event again
        await().atMost(Duration.ofSeconds(30)).until(() -> duplicates() >= duplicatesBefore + 1);

        assertThat(notifications.findByEvent(eventId)).hasSize(2);
        awaitNoLag();
    }

    // (c)
    @Test
    void afterARestartTheConsumerCatchesUpFromTheCommittedOffset() throws Exception {
        String from = account(), to = account();
        UUID first = UUID.randomUUID();
        publish(from, first, from, to, "1.00");
        awaitProcessed(first);
        awaitNoLag();
        double duplicatesBefore = duplicates();

        MessageListenerContainer container = registry.getListenerContainer(TransferCompletedListener.LISTENER_ID);
        container.stop();   // consumer stopped
        List<UUID> missed = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        for (UUID id : missed) {
            publish(from, id, from, to, "2.00");
        }
        Thread.sleep(3000);
        assertThat(missed).noneMatch(processedEvents::exists);   // nobody is reading

        container.start();
        for (UUID id : missed) {
            awaitProcessed(id);
        }

        assertThat(missed).allSatisfy(id -> assertThat(notifications.findByEvent(id)).hasSize(2));
        assertThat(duplicates()).isEqualTo(duplicatesBefore);   // it did NOT start over from offset 0
        awaitNoLag();
    }

    // (d)
    @Test
    void invalidJsonGoesStraightToTheDltAndTheNextValidMessageIsStillProcessed() throws Exception {
        String from = account(), to = account();
        String badPayload = "{this is not json " + UUID.randomUUID();
        UUID next = UUID.randomUUID();
        double duplicatesBefore = duplicates(), deadBefore = deadLettered();

        // same key = same partition, so the valid message queues up right behind the bad one
        kafka.send(new ProducerRecord<>(Topics.TRANSFERS_COMPLETED, from, badPayload)).get();
        publish(from, next, from, to, "7.00");

        awaitProcessed(next);   // not blocked by the poison message
        List<ConsumerRecord<String, String>> dead = readTopic(Topics.TRANSFERS_COMPLETED_DLT, badPayload);
        assertThat(dead).hasSize(1);
        assertThat(dead.get(0).key()).isEqualTo(from);
        assertThat(notifications.findByEvent(next)).hasSize(2);
        assertThat(duplicates()).isEqualTo(duplicatesBefore);
        assertThat(deadLettered() - deadBefore).isEqualTo(1);   // dead.lettered.events moved by exactly one
        awaitNoLag();   // the bad message's offset was committed too, so it is not read again after a restart
    }

    // (e)
    @Test
    void crashAfterTheDbCommitBeforeTheAckRedeliversTheEventAndItIsSkippedAsDuplicate() throws Exception {
        String from = account(), to = account();
        UUID eventId = UUID.randomUUID();
        double duplicatesBefore = duplicates();
        // 1st delivery: do the real work (DB commit), then "crash" before the offset can be acknowledged.
        // 2nd delivery: real behaviour.
        doAnswer(inv -> {
            inv.callRealMethod();
            throw new IllegalStateException("simulated crash after DB commit, before ack");
        }).doCallRealMethod().when(handler).handle(eq(eventId.toString()), any());

        publish(from, eventId, from, to, "9.99");

        await().atMost(Duration.ofSeconds(30)).until(() -> duplicates() >= duplicatesBefore + 1);
        verify(handler, times(2)).handle(eq(eventId.toString()), any());   // delivered twice
        assertThat(notifications.findByEvent(eventId)).hasSize(2);          // but handled once
        awaitNoLag();                                                        // the 2nd delivery was acked
    }

    // ---- Step 2D: rate limiting (limit 3 per account per minute in these tests) ----

    // (a) + (b)
    @Test
    void fiveEventsInOneMinuteGiveThreeSentAndTwoSuppressedAndOtherAccountsAreUnaffected() throws Exception {
        pinToMinute();
        double sentBefore = sent(), suppressedBefore = suppressed();
        String busy = account(), other = account();
        List<UUID> events = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            UUID id = UUID.randomUUID();
            events.add(id);
            publish(busy, id, busy, account(), "1.00");   // same key: processed in this order
        }
        UUID otherEvent = UUID.randomUUID();
        publish(other, otherEvent, other, account(), "1.00");
        for (UUID id : events) {
            awaitProcessed(id);
        }
        awaitProcessed(otherEvent);

        List<NotificationStatus> busyDebits = events.stream().map(id -> debitOf(id).status()).toList();
        assertThat(busyDebits).containsExactly(NotificationStatus.SENT, NotificationStatus.SENT, NotificationStatus.SENT,
                NotificationStatus.SUPPRESSED, NotificationStatus.SUPPRESSED);
        // (b) the other account has its own counter
        assertThat(debitOf(otherEvent).status()).isEqualTo(NotificationStatus.SENT);
        // each receiving account got only one alert, so every credit is SENT
        assertThat(events).allSatisfy(id -> assertThat(creditOf(id).status()).isEqualTo(NotificationStatus.SENT));
        assertThat(statusesViaApi(busy, "SUPPRESSED")).hasSize(2);
        assertThat(statusesViaApi(busy, "SENT")).hasSize(3);
        // the notifications counter agrees: 6 events x 2 alerts = 12, of which 2 were suppressed. Counted just after the commit.
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(suppressed() - suppressedBefore).isEqualTo(2);
            assertThat(sent() - sentBefore).isEqualTo(10);
        });
    }

    // (c)
    @Test
    void afterTheWindowPassesTheAccountCanSendAgain() throws Exception {
        Instant minute = pinToMinute();
        String from = account();
        List<UUID> first = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            UUID id = UUID.randomUUID();
            first.add(id);
            publish(from, id, from, account(), "1.00");
            awaitProcessed(id);
        }
        assertThat(debitOf(first.get(3)).status()).isEqualTo(NotificationStatus.SUPPRESSED);

        clock.set(minute.plusSeconds(60));   // next minute = new window, new key
        UUID later = UUID.randomUUID();
        publish(from, later, from, account(), "1.00");
        awaitProcessed(later);

        assertThat(debitOf(later).status()).isEqualTo(NotificationStatus.SENT);
    }

    // (d)
    @Test
    void prometheusEndpointServesTheMetricsWithTheApplicationTagIncludingConsumerLag() throws Exception {
        String text = mvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getContentAsString();

        assertThat(text).contains("notifications_total{application=\"notification-service\",status=\"SENT\"}");
        assertThat(text).contains("notifications_total{application=\"notification-service\",status=\"SUPPRESSED\"}");
        assertThat(text).contains("dead_lettered_events_total{application=\"notification-service\"}");
        assertThat(text).contains("ratelimit_redis_unavailable_total{application=\"notification-service\"}");
        // Spring Kafka's built-in consumer metrics: this is what the dashboard's lag panel reads
        assertThat(text).contains("kafka_consumer_fetch_manager_records_lag_max{application=\"notification-service\"");
        assertThat(text).contains("hikaricp_connections_active{application=\"notification-service\"");
    }

    @Test
    void whenRedisIsDownAlertsAreSentAndAWarningIsLogged(CapturedOutput output) throws Exception {
        String from = account(), to = account();
        UUID eventId = UUID.randomUUID();
        double unavailableBefore = redisUnavailable();
        var docker = DockerClientFactory.instance().client();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            publish(from, eventId, from, to, "3.00");
            awaitProcessed(eventId);
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }

        assertThat(notifications.findByEvent(eventId)).hasSize(2)
                .allSatisfy(n -> assertThat(n.status()).isEqualTo(NotificationStatus.SENT));
        assertThat(output.getOut()).contains("event=RATE_LIMIT_REDIS_UNAVAILABLE account=" + from);
        assertThat(redisUnavailable() - unavailableBefore).isEqualTo(2);   // the debit and the credit alert both failed open
        verify(handler, times(1)).handle(eq(eventId.toString()), any());   // no retry: nothing failed
        awaitNoLag();
    }

    // (e)
    @Test
    void aDuplicateEventDoesNotConsumeQuota() throws Exception {
        Instant minute = pinToMinute();
        String from = account();
        UUID eventId = UUID.randomUUID();
        double duplicatesBefore = duplicates();

        publish(from, eventId, from, account(), "4.00");
        publish(from, eventId, from, account(), "4.00");
        publish(from, eventId, from, account(), "4.00");
        await().atMost(Duration.ofSeconds(30)).until(() -> duplicates() >= duplicatesBefore + 2);

        String key = NotificationRateLimiter.key(from, minute.getEpochSecond() / 60);
        assertThat(redis.opsForValue().get(key)).isEqualTo("1");   // counted once, not three times
        assertThat(redis.getExpire(key)).isBetween(1L, 60L);
    }

    // (f)
    @Test
    void suppressedEventsAreStillAckedAndRecordedAsProcessed() throws Exception {
        pinToMinute();
        String from = account();
        List<UUID> events = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            UUID id = UUID.randomUUID();
            events.add(id);
            publish(from, id, from, account(), "1.00");
        }
        for (UUID id : events) {
            awaitProcessed(id);
        }
        UUID suppressed = events.get(3);

        assertThat(debitOf(suppressed).status()).isEqualTo(NotificationStatus.SUPPRESSED);
        assertThat(processedEvents.exists(suppressed)).isTrue();
        verify(handler, times(1)).handle(eq(suppressed.toString()), any());   // no retry, so no dead-letter either
        awaitNoLag();                                                          // offset committed
    }

    @Test
    void apiListsNotificationsNewestFirst() throws Exception {
        String from = account(), to = account();
        UUID e1 = UUID.randomUUID(), e2 = UUID.randomUUID();
        publish(from, e1, from, to, "1.11");
        awaitProcessed(e1);
        publish(from, e2, from, to, "2.22");
        awaitProcessed(e2);

        String body = mvc.perform(get("/api/v1/notifications").param("account", from))
                .andReturn().getResponse().getContentAsString();

        var list = json.readTree(body);
        assertThat(list).hasSize(2);
        assertThat(list.get(0).get("message").asText()).contains("2.22");   // newest first
        assertThat(list.get(1).get("message").asText()).contains("1.11");
        assertThat(list.get(0).get("type").asText()).isEqualTo("DEBIT");
        assertThat(mvc.perform(get("/api/v1/notifications").param("account", "bad account!"))
                .andReturn().getResponse().getStatus()).isEqualTo(400);
        assertThat(list.get(0).get("status").asText()).isEqualTo("SENT");
        assertThat(mvc.perform(get("/api/v1/notifications").param("account", from).param("status", "NOPE"))
                .andReturn().getResponse().getStatus()).isEqualTo(400);
        assertThat(mvc.perform(get("/actuator/health")).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    // ---- helpers ----

    /** Pins the clock to the start of a minute, so a test cannot straddle two rate-limit windows. */
    private Instant pinToMinute() {
        long minute = Instant.now().getEpochSecond() / 60 + ThreadLocalRandom.current().nextInt(1_000, 1_000_000);
        Instant start = Instant.ofEpochSecond(minute * 60 + 5);
        clock.set(start);
        return start;
    }

    private Notification debitOf(UUID eventId) {
        return notifications.findByEvent(eventId).stream().filter(n -> n.type() == NotificationType.DEBIT).findFirst().orElseThrow();
    }

    private Notification creditOf(UUID eventId) {
        return notifications.findByEvent(eventId).stream().filter(n -> n.type() == NotificationType.CREDIT).findFirst().orElseThrow();
    }

    private List<String> statusesViaApi(String account, String status) throws Exception {
        String body = mvc.perform(get("/api/v1/notifications").param("account", account).param("status", status))
                .andReturn().getResponse().getContentAsString();
        List<String> statuses = new ArrayList<>();
        json.readTree(body).forEach(n -> statuses.add(n.get("status").asText()));
        assertThat(statuses).containsOnly(status);
        return statuses;
    }

    private static String account() {
        return "ACC-" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }

    private double sent() {
        return metrics.get("notifications").tag("status", "SENT").counter().count();
    }

    private double suppressed() {
        return metrics.get("notifications").tag("status", "SUPPRESSED").counter().count();
    }

    private double deadLettered() {
        return metrics.get("dead.lettered.events").counter().count();
    }

    private double redisUnavailable() {
        return metrics.get("ratelimit.redis.unavailable").counter().count();
    }

    private double duplicates() {
        return metrics.get("notification.events.duplicate").counter().count();
    }

    private void awaitProcessed(UUID eventId) {
        await().atMost(Duration.ofSeconds(60)).until(() -> processedEvents.exists(eventId));
    }

    /** Publishes a TransferCompleted message the way banking-service's outbox does (key = from account, headers). */
    private void publish(String key, UUID eventId, String from, String to, String amount) throws Exception {
        String correlationId = "it-" + UUID.randomUUID();
        String payload = json.writeValueAsString(Map.of(
                "eventId", eventId.toString(), "transferId", 1, "fromAccount", from, "toAccount", to,
                "amount", amount, "currency", "USD", "journalEntryId", 1,
                "correlationId", correlationId, "occurredAt", "2026-12-09T10:00:00Z"));
        ProducerRecord<String, String> record = new ProducerRecord<>(Topics.TRANSFERS_COMPLETED, key, payload);
        record.headers().add("eventId", eventId.toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("correlationId", correlationId.getBytes(StandardCharsets.UTF_8));
        kafka.send(record).get();
    }

    /** Total lag of our consumer group over all partitions: 0 means every offset has been committed. */
    private void awaitNoLag() {
        await().atMost(Duration.ofSeconds(30)).until(() -> lag() == 0);
    }

    private long lag() throws Exception {
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            Map<TopicPartition, OffsetAndMetadata> committed =
                    admin.listConsumerGroupOffsets(groupId).partitionsToOffsetAndMetadata().get();
            Map<TopicPartition, OffsetSpec> latest = new java.util.HashMap<>();
            for (int p = 0; p < Topics.PARTITIONS; p++) {
                latest.put(new TopicPartition(Topics.TRANSFERS_COMPLETED, p), OffsetSpec.latest());
            }
            long lag = 0;
            for (var end : admin.listOffsets(latest).all().get().entrySet()) {
                OffsetAndMetadata c = committed.get(end.getKey());
                lag += end.getValue().offset() - (c == null ? 0 : c.offset());
            }
            return lag;
        }
    }

    /** Reads a whole topic from the start and returns the records whose value equals {@code value}. */
    private List<ConsumerRecord<String, String>> readTopic(String topic, String value) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p)) {
            consumer.subscribe(List.of(topic));
            long deadline = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < deadline && found.isEmpty()) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    if (value.equals(r.value())) {
                        found.add(r);
                    }
                }
            }
        }
        return found;
    }
}
