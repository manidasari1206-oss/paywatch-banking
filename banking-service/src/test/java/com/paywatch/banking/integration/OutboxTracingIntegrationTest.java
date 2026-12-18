package com.paywatch.banking.integration;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.outbox.OutboxEvent;
import com.paywatch.banking.outbox.OutboxRepository;
import com.paywatch.banking.outbox.OutboxWriter;
import com.paywatch.banking.outbox.Topics;
import com.paywatch.banking.service.TransferService;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class OutboxTracingIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    TransferService transferService;
    @Autowired
    OutboxRepository outbox;
    @Autowired
    Tracer tracer;

    @Test
    void thePublishedRecordContinuesTheTraceOfTheTransfer() {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");

        Span request = tracer.nextSpan().name("test request").start();   // stands in for the HTTP server span
        Transfer t;
        try (Tracer.SpanInScope ignored = tracer.withSpan(request)) {
            t = transferService.transfer(new TransferRequest(a.getAccountNumber(), b.getAccountNumber(),
                    new BigDecimal("1.00"), null));
        } finally {
            request.end();
        }
        String traceId = request.context().traceId();

        OutboxEvent event = outbox.findByAggregate(OutboxWriter.AGGREGATE_TRANSFER, t.getId().toString()).get(0);
        assertThat(event.traceparent()).startsWith("00-" + traceId + "-");

        // published later by the scheduler thread, which has no trace of its own
        assertThat(header(recordOf(event.id()), "traceparent")).startsWith("00-" + traceId + "-");
    }

    @Test
    void aRowWithoutTraceparentIsStillPublished() {
        UUID id = UUID.randomUUID();
        outbox.insert(new OutboxEvent(id, OutboxWriter.AGGREGATE_TRANSFER, "0", OutboxWriter.TRANSFER_COMPLETED,
                "ACC-OLD-ROW", "{\"eventId\":\"" + id + "\"}", null, Instant.now(), 0, null));

        assertThat(recordOf(id).key()).isEqualTo("ACC-OLD-ROW");
        await().atMost(Duration.ofSeconds(30)).until(() -> outbox.publishedAt(id) != null);
    }

    /** Waits for the record with this eventId header. */
    private ConsumerRecord<String, String> recordOf(UUID eventId) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "trace-it-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p)) {
            consumer.subscribe(List.of(Topics.TRANSFERS_COMPLETED));
            long deadline = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    if (eventId.toString().equals(header(r, "eventId"))) {
                        return r;
                    }
                }
            }
        }
        throw new AssertionError("event " + eventId + " never reached Kafka");
    }

    private static String header(ConsumerRecord<String, String> r, String name) {
        Header h = r.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }
}
