package com.paywatch.banking.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.OperationFailedException;
import com.paywatch.banking.idempotency.IdempotentResponse;
import com.paywatch.banking.idempotency.IdempotentTransferHandler;
import com.paywatch.banking.outbox.OutboxEvent;
import com.paywatch.banking.outbox.OutboxRepository;
import com.paywatch.banking.outbox.OutboxWriter;
import com.paywatch.banking.outbox.Topics;
import com.paywatch.banking.repository.JournalLineRepository;
import com.paywatch.banking.service.TransferService;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.testcontainers.DockerClientFactory;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

class OutboxIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    TransferService transferService;
    @Autowired
    IdempotentTransferHandler idempotentTransfers;
    @Autowired
    OutboxRepository outbox;
    @Autowired
    JournalLineRepository lines;
    @Autowired
    ObjectMapper json;
    @SpyBean
    OutboxWriter outboxWriter;   // real behaviour unless a test stubs it

    @AfterEach
    void cleanUp() {
        MDC.clear();
        Mockito.reset(outboxWriter);
    }

    private static TransferRequest req(Account from, Account to, String amount) {
        return new TransferRequest(from.getAccountNumber(), to.getAccountNumber(), new BigDecimal(amount), null);
    }

    private List<OutboxEvent> eventsFor(Transfer t) {
        return outbox.findByAggregate(OutboxWriter.AGGREGATE_TRANSFER, t.getId().toString());
    }

    private void awaitPublished(List<OutboxEvent> events) {
        await().atMost(Duration.ofSeconds(30)).until(() ->
                events.stream().allMatch(e -> outbox.publishedAt(e.id()) != null));
    }

    // (a)
    @Test
    void completedTransferCreatesOneOutboxRowAndOneKafkaMessageKeyedByFromAccount() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        MDC.put("correlationId", "outbox-it-" + UUID.randomUUID());

        Transfer t = transferService.transfer(req(a, b, "12.34"));

        List<OutboxEvent> events = eventsFor(t);
        assertThat(events).hasSize(1);
        OutboxEvent event = events.get(0);
        assertThat(event.eventType()).isEqualTo("TransferCompleted");
        assertThat(event.partitionKey()).isEqualTo(a.getAccountNumber());
        awaitPublished(events);

        List<ConsumerRecord<String, String>> records = consume(Set.of(event.id().toString()));
        assertThat(records).hasSize(1);
        ConsumerRecord<String, String> record = records.get(0);
        assertThat(record.key()).isEqualTo(a.getAccountNumber());
        assertThat(header(record, "correlationId")).isEqualTo(MDC.get("correlationId"));
        JsonNode payload = json.readTree(record.value());
        assertThat(payload.get("eventId").asText()).isEqualTo(event.id().toString());
        assertThat(payload.get("transferId").asLong()).isEqualTo(t.getId());
        assertThat(payload.get("fromAccount").asText()).isEqualTo(a.getAccountNumber());
        assertThat(payload.get("toAccount").asText()).isEqualTo(b.getAccountNumber());
        assertThat(payload.get("amount").asText()).isEqualTo("12.34");
        assertThat(payload.get("currency").asText()).isEqualTo("USD");
        assertThat(payload.get("journalEntryId").asLong()).isEqualTo(t.getJournalEntryId());
        assertThat(payload.get("correlationId").asText()).isEqualTo(MDC.get("correlationId"));
        assertThat(payload.has("occurredAt")).isTrue();
    }

    // (b)
    @Test
    void rejectedTransferAndIdempotentReplayCreateNoOutboxRow() {
        Account poor = newAccount("1.00");
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");

        assertThat(catchThrowable(() -> transferService.transfer(req(poor, b, "50.00"))))
                .isInstanceOf(BusinessRejectionException.class);
        assertThat(outbox.findByPartitionKey(poor.getAccountNumber())).isEmpty();

        String key = "outbox-replay-" + UUID.randomUUID();
        IdempotentResponse first = idempotentTransfers.submit(key, req(a, b, "5.00"));
        IdempotentResponse replay = idempotentTransfers.submit(key, req(a, b, "5.00"));

        assertThat(replay.replay()).isTrue();
        assertThat(replay.transferId()).isEqualTo(first.transferId());
        assertThat(outbox.findByAggregate(OutboxWriter.AGGREGATE_TRANSFER, first.transferId().toString())).hasSize(1);
        assertThat(outbox.findByPartitionKey(a.getAccountNumber())).hasSize(1);
    }

    // (c)
    @Test
    void crashAfterTheOutboxInsertRollsTheOutboxRowBackToo() {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        long linesBefore = lines.countByAccountId(a.getId());
        doAnswer(inv -> {
            inv.callRealMethod();   // the outbox row really is inserted...
            throw new IllegalStateException("simulated crash after outbox insert");   // ...then the transaction dies
        }).when(outboxWriter).transferCompleted(any(), any());

        Throwable thrown = catchThrowable(() -> transferService.transfer(req(a, b, "10.00")));

        assertThat(thrown).isInstanceOf(OperationFailedException.class);
        assertThat(outbox.findByPartitionKey(a.getAccountNumber())).isEmpty();
        assertThat(lines.countByAccountId(a.getId())).isEqualTo(linesBefore);
        assertThat(balanceOf(a)).isEqualByComparingTo("100.00");
    }

    /**
     * (d) Kafka unreachable (container paused). Guarantee tested: nothing is marked published while Kafka is
     * down, every event reaches Kafka afterwards, and every copy carries its eventId. NOT guaranteed: a single
     * copy. A send the producer gave up on (delivery timeout) may still be appended by the broker once it
     * comes back, and our retry adds a second copy: at-least-once. Consumers de-duplicate by eventId
     * (see docs/outbox.md).
     */
    @Test
    void whileKafkaIsDownRowsWaitAndAfterwardsEveryEventIsPublished() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        var docker = DockerClientFactory.instance().client();
        // Warm-up: Kafka goes down while the app is already running and publishing (topic checked, metadata cached)
        awaitPublished(eventsFor(transferService.transfer(req(a, b, "0.50"))));

        List<OutboxEvent> events = new ArrayList<>();
        docker.pauseContainerCmd(KAFKA.getContainerId()).exec();   // broker unreachable, same port afterwards
        try {
            for (int i = 1; i <= 3; i++) {
                events.addAll(eventsFor(transferService.transfer(req(a, b, i + ".00"))));
            }
            assertThat(events).hasSize(3);
            // the publisher tries, fails, records the error and backs off
            await().atMost(Duration.ofSeconds(30)).until(() -> attemptsOf(events.get(0)) >= 1);
            assertThat(events).allSatisfy(e -> assertThat(outbox.publishedAt(e.id())).isNull());
        } finally {
            docker.unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        awaitPublished(events);
        Set<String> ids = events.stream().map(e -> e.id().toString()).collect(Collectors.toSet());
        Map<String, Long> copiesPerEvent = consume(ids).stream()
                .collect(Collectors.groupingBy(r -> header(r, "eventId"), Collectors.counting()));
        assertThat(copiesPerEvent).hasSize(3);   // every event arrived, each copy identifiable by eventId
        assertThat(copiesPerEvent.values()).allSatisfy(copies -> assertThat(copies).isBetween(1L, 2L));
        assertThat(attemptsOf(events.get(0))).isGreaterThanOrEqualTo(1);   // the failure was recorded on the row
    }

    // (e)
    @Test
    void transfersFromTheSameAccountLandOnTheSamePartitionInOrder() {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        Account c = newAccount("0.00");

        OutboxEvent first = eventsFor(transferService.transfer(req(a, b, "1.00"))).get(0);
        OutboxEvent second = eventsFor(transferService.transfer(req(a, c, "2.00"))).get(0);
        awaitPublished(List.of(first, second));

        Map<String, ConsumerRecord<String, String>> byId = consume(Set.of(first.id().toString(), second.id().toString()))
                .stream().collect(Collectors.toMap(r -> header(r, "eventId"), Function.identity()));
        ConsumerRecord<String, String> r1 = byId.get(first.id().toString());
        ConsumerRecord<String, String> r2 = byId.get(second.id().toString());
        assertThat(r1.partition()).isEqualTo(r2.partition());
        assertThat(r1.offset()).isLessThan(r2.offset());
    }

    // ---- helpers ----

    private int attemptsOf(OutboxEvent e) {
        return outbox.findByAggregate(e.aggregateType(), e.aggregateId()).get(0).attempts();
    }

    /** Reads the topic from the start until all ids are seen, then 2 s more to catch duplicates. */
    private List<ConsumerRecord<String, String>> consume(Set<String> eventIds) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p)) {
            consumer.subscribe(List.of(Topics.TRANSFERS_COMPLETED));
            long deadline = System.currentTimeMillis() + 30_000;
            long settleUntil = Long.MAX_VALUE;
            while (System.currentTimeMillis() < Math.min(deadline, settleUntil)) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    if (eventIds.contains(header(r, "eventId"))) {
                        found.add(r);
                    }
                }
                boolean allSeen = found.stream().map(r -> header(r, "eventId")).collect(Collectors.toSet())
                        .containsAll(eventIds);
                if (allSeen && settleUntil == Long.MAX_VALUE) {
                    settleUntil = System.currentTimeMillis() + 2_000;
                }
            }
        }
        return found;
    }

    private static String header(ConsumerRecord<String, String> r, String name) {
        Header h = r.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }
}
