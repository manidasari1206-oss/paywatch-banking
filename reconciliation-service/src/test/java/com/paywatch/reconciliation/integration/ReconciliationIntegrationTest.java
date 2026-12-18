package com.paywatch.reconciliation.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.reconciliation.consumer.Topics;
import com.paywatch.reconciliation.domain.Discrepancy;
import com.paywatch.reconciliation.domain.DiscrepancyStatus;
import com.paywatch.reconciliation.domain.DiscrepancyType;
import com.paywatch.reconciliation.domain.ReconRun;
import com.paywatch.reconciliation.domain.RunStatus;
import com.paywatch.reconciliation.domain.RunTrigger;
import com.paywatch.reconciliation.repository.DiscrepancyRepository;
import com.paywatch.reconciliation.repository.ReceivedEventRepository;
import com.paywatch.reconciliation.service.ReconciliationService;
import io.micrometer.core.instrument.MeterRegistry;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Real Postgres and Kafka (Testcontainers); banking-service is a MockWebServer whose answers each test sets up.
 * One class on purpose: one Spring context = one consumer in the group.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability(tracing = false)   // Spring Boot tests switch metric exporters off by default; /actuator/prometheus needs this
class ReconciliationIntegrationTest {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.8.0");
    static final MockWebServer BANKING = new MockWebServer();
    static final FakeBanking BANK = new FakeBanking();
    static final AtomicLong IDS = new AtomicLong(1000);
    static final Instant OLD = Instant.now().minus(Duration.ofMinutes(10));   // well outside the 120 s grace window

    static {
        POSTGRES.start();
        KAFKA.start();
        BANKING.setDispatcher(BANK);
        try {
            BANKING.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("recon.banking.base-url", () -> BANKING.url("/").toString());
        registry.add("recon.banking.page-size", () -> "2");          // small pages: paging is exercised too
        registry.add("recon.banking.read-timeout-ms", () -> "2000");
        registry.add("recon.schedule.enabled", () -> "false");       // tests trigger runs themselves
        registry.add("recon.grace-seconds", () -> "120");
        registry.add("recon.min-transfer-id", () -> "1");
        registry.add("recon.retry.backoff-ms", () -> "300");
    }

    @Autowired
    ReconciliationService reconciliation;
    @Autowired
    DiscrepancyRepository discrepancies;
    @Autowired
    ReceivedEventRepository events;
    @Autowired
    com.paywatch.reconciliation.repository.ReconRunRepository runRepository;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MeterRegistry metrics;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    @BeforeEach
    void cleanState() {
        BANK.reset();
        jdbc.execute("TRUNCATE received_events, discrepancies, recon_runs RESTART IDENTITY");
    }

    @Test
    void whenEverythingMatchesThereAreNoDiscrepancies() throws Exception {
        for (int i = 0; i < 3; i++) {
            long id = BANK.transfer("ACC-1", "ACC-2", "10.00", OLD);
            publishAndAwait(id, "ACC-1", "ACC-2", "10.00", BANK.journalOf(id));
        }

        ReconRun run = reconciliation.run(RunTrigger.MANUAL);

        assertThat(run.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(run.transfersChecked()).isEqualTo(3);   // 2 pages of size 2
        assertThat(run.eventsChecked()).isEqualTo(3);
        assertThat(run.matched()).isEqualTo(3);
        assertThat(run.discrepanciesFound()).isZero();
        assertThat(discrepancies.find(null, 100)).isEmpty();
        assertThat(BANK.lastCorrelationId).isEqualTo("recon-run-" + run.id());   // correlation id travels to banking
    }

    @Test
    void aCompletedTransferWithoutEventIsAMissingEvent() throws Exception {
        long withEvent = BANK.transfer("ACC-1", "ACC-2", "5.00", OLD);
        long without = BANK.transfer("ACC-3", "ACC-4", "6.00", OLD);
        publishAndAwait(withEvent, "ACC-1", "ACC-2", "5.00", BANK.journalOf(withEvent));

        ReconRun run = reconciliation.run(RunTrigger.MANUAL);

        assertThat(run.matched()).isEqualTo(1);
        assertThat(run.discrepanciesFound()).isEqualTo(1);
        Discrepancy d = onlyOpen();
        assertThat(d.type()).isEqualTo(DiscrepancyType.MISSING_EVENT);
        assertThat(d.transferId()).isEqualTo(without);
        assertThat(d.account()).isEqualTo("ACC-3");
        assertThat(d.firstSeenRunId()).isEqualTo(run.id());
    }

    @Test
    void anEventWithoutACompletedTransferIsAPhantom() throws Exception {
        long unknown = IDS.incrementAndGet();                       // banking answers 404
        long rejected = IDS.incrementAndGet();
        BANK.statusById.put(rejected, "REJECTED");                 // exists, but not COMPLETED
        publishAndAwait(unknown, "ACC-1", "ACC-2", "1.00", 1L);
        publishAndAwait(rejected, "ACC-1", "ACC-2", "2.00", null);

        reconciliation.run(RunTrigger.MANUAL);

        List<Discrepancy> open = discrepancies.find(DiscrepancyStatus.OPEN, 100);
        assertThat(open).extracting(Discrepancy::type).containsOnly(DiscrepancyType.PHANTOM_EVENT);
        assertThat(open).filteredOn(d -> d.transferId() == unknown).singleElement()
                .satisfies(d -> assertThat(d.actual()).isEqualTo("not found"));
        assertThat(open).filteredOn(d -> d.transferId() == rejected).singleElement()
                .satisfies(d -> assertThat(d.actual()).isEqualTo("status REJECTED"));
    }

    @Test
    void anEventThatDisagreesWithItsTransferIsAMismatch() throws Exception {
        long id = BANK.transfer("ACC-1", "ACC-2", "10.00", OLD);
        publishAndAwait(id, "ACC-1", "ACC-2", "12.00", BANK.journalOf(id) + 1);   // wrong amount and journal entry

        ReconRun run = reconciliation.run(RunTrigger.MANUAL);

        assertThat(run.matched()).isZero();
        Discrepancy d = onlyOpen();
        assertThat(d.type()).isEqualTo(DiscrepancyType.MISMATCH);
        assertThat(d.transferId()).isEqualTo(id);
        assertThat(d.expected()).isEqualTo("amount=10.00 journalEntryId=" + BANK.journalOf(id));
        assertThat(d.actual()).isEqualTo("amount=12.00 journalEntryId=" + (BANK.journalOf(id) + 1));
    }

    @Test
    void anUnbalancedLedgerAndABalanceDriftAreReported() {
        double completedBefore = runs("COMPLETED");
        BANK.totalDebits = "100.00";
        BANK.totalCredits = "90.00";
        BANK.account("ACC-7", "50.00", "40.00");   // balance column says 50, journal lines say 40
        BANK.account("ACC-8", "20.00", "20.00");   // fine

        reconciliation.run(RunTrigger.MANUAL);

        List<Discrepancy> open = discrepancies.find(DiscrepancyStatus.OPEN, 100);
        assertThat(open).extracting(Discrepancy::type)
                .containsExactlyInAnyOrder(DiscrepancyType.UNBALANCED_LEDGER, DiscrepancyType.BALANCE_DRIFT);
        Discrepancy drift = open.stream().filter(d -> d.type() == DiscrepancyType.BALANCE_DRIFT).findFirst().orElseThrow();
        assertThat(drift.account()).isEqualTo("ACC-7");
        assertThat(drift.expected()).isEqualTo("40.00");   // what the ledger says it should be
        assertThat(drift.actual()).isEqualTo("50.00");     // what the balance column says
        // metrics: the run was counted, and the gauge is read from the table, per type
        assertThat(runs("COMPLETED") - completedBefore).isEqualTo(1);
        assertThat(open(DiscrepancyType.UNBALANCED_LEDGER)).isEqualTo(1);
        assertThat(open(DiscrepancyType.BALANCE_DRIFT)).isEqualTo(1);
        assertThat(open(DiscrepancyType.MISSING_EVENT)).isZero();
    }

    @Test
    void aDiscrepancyIsNotDuplicatedAndResolvesWhenTheEventArrives() throws Exception {
        long id = BANK.transfer("ACC-1", "ACC-2", "3.00", OLD);
        ReconRun first = reconciliation.run(RunTrigger.MANUAL);
        ReconRun second = reconciliation.run(RunTrigger.MANUAL);   // still missing: same row, not a new one
        assertThat(discrepancies.find(null, 100)).hasSize(1);
        assertThat(onlyOpen().firstSeenRunId()).isEqualTo(first.id());
        assertThat(second.discrepanciesFound()).isEqualTo(1);

        publishAndAwait(id, "ACC-1", "ACC-2", "3.00", BANK.journalOf(id));   // the late event
        ReconRun third = reconciliation.run(RunTrigger.MANUAL);

        assertThat(third.matched()).isEqualTo(1);
        assertThat(discrepancies.find(DiscrepancyStatus.OPEN, 100)).isEmpty();
        Discrepancy resolved = discrepancies.find(DiscrepancyStatus.RESOLVED, 100).get(0);
        assertThat(resolved.transferId()).isEqualTo(id);
        assertThat(resolved.resolvedAt()).isNotNull();
    }

    @Test
    void transfersInsideTheGraceWindowAreNotCompared() throws Exception {
        long old = BANK.transfer("ACC-1", "ACC-2", "1.00", OLD);
        publishAndAwait(old, "ACC-1", "ACC-2", "1.00", BANK.journalOf(old));
        BANK.transfer("ACC-1", "ACC-2", "2.00", Instant.now());                 // recent, no event yet: not missing
        long recentWithEvent = BANK.transfer("ACC-1", "ACC-2", "3.00", Instant.now());
        publishAndAwait(recentWithEvent, "ACC-1", "ACC-2", "3.00", BANK.journalOf(recentWithEvent));   // not a phantom

        ReconRun run = reconciliation.run(RunTrigger.MANUAL);

        assertThat(run.transfersChecked()).isEqualTo(1);
        assertThat(run.matched()).isEqualTo(1);
        assertThat(run.discrepanciesFound()).isZero();
        assertThat(discrepancies.find(null, 100)).isEmpty();
    }

    @Test
    void whenBankingIsDownTheRunFailsAndNothingIsOpenedOrResolved() throws Exception {
        long id = BANK.transfer("ACC-1", "ACC-2", "4.00", OLD);
        BANK.transfer("ACC-5", "ACC-6", "4.00", OLD);
        double failedBefore = runs("FAILED"), completedBefore = runs("COMPLETED");
        reconciliation.run(RunTrigger.MANUAL);                          // 2 x MISSING_EVENT
        assertThat(discrepancies.find(DiscrepancyStatus.OPEN, 100)).hasSize(2);

        publishAndAwait(id, "ACC-1", "ACC-2", "4.00", BANK.journalOf(id));   // would resolve one of them...
        BANK.down = true;                                                    // ...but banking is unreachable
        ReconRun failed = reconciliation.run(RunTrigger.MANUAL);

        assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
        assertThat(failed.error()).contains("BankingUnavailableException");
        assertThat(failed.finishedAt()).isNotNull();
        assertThat(discrepancies.find(DiscrepancyStatus.OPEN, 100)).hasSize(2);   // untouched
        assertThat(discrepancies.find(DiscrepancyStatus.RESOLVED, 100)).isEmpty();
        assertThat(runs("FAILED") - failedBefore).isEqualTo(1);
        assertThat(open(DiscrepancyType.MISSING_EVENT)).isEqualTo(2);   // the gauge did not change either

        BANK.down = false;
        ReconRun recovered = reconciliation.run(RunTrigger.MANUAL);          // a failed run does not block the next
        assertThat(recovered.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(discrepancies.find(DiscrepancyStatus.OPEN, 100)).hasSize(1);
        assertThat(runs("COMPLETED") - completedBefore).isEqualTo(2);   // first and third run
        assertThat(open(DiscrepancyType.MISSING_EVENT)).isEqualTo(1);
    }

    @Test
    void aSecondRunWhileOneIsRunningIsCountedAsSkippedAndTheMetricsAreServedWithTheApplicationTag() throws Exception {
        double skippedBefore = runs("SKIPPED");
        long running = runRepository.start(RunTrigger.MANUAL, Instant.now());   // a run that is still RUNNING

        assertThatThrownBy(() -> reconciliation.run(RunTrigger.SCHEDULED))
                .isInstanceOf(com.paywatch.reconciliation.exception.RunAlreadyInProgressException.class);
        runRepository.fail(running, Instant.now(), "test cleanup");

        assertThat(runs("SKIPPED") - skippedBefore).isEqualTo(1);
        String text = mvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getContentAsString();
        assertThat(text).contains("recon_runs_total{application=\"reconciliation-service\",status=\"COMPLETED\"}");
        assertThat(text).contains("recon_runs_total{application=\"reconciliation-service\",status=\"FAILED\"}");
        assertThat(text).contains("recon_runs_total{application=\"reconciliation-service\",status=\"SKIPPED\"}");
        assertThat(text).contains("recon_discrepancies_open{application=\"reconciliation-service\",type=\"MISSING_EVENT\"}");
        assertThat(text).contains("dead_lettered_events_total{application=\"reconciliation-service\"}");
        assertThat(text).contains("recon_events_duplicate_total{application=\"reconciliation-service\"}");
        assertThat(text).contains("kafka_consumer_fetch_manager_records_lag_max{application=\"reconciliation-service\"");
    }

    @Test
    void aDuplicateEventIsStoredOnce() throws Exception {
        long id = IDS.incrementAndGet();
        UUID eventId = UUID.randomUUID();
        double before = duplicates();

        publish(eventId, id, "ACC-1", "ACC-2", "9.00", 1L);
        publish(eventId, id, "ACC-1", "ACC-2", "9.00", 1L);

        await().atMost(Duration.ofSeconds(30)).until(() -> duplicates() >= before + 1);
        assertThat(events.countByEventId(eventId)).isEqualTo(1);
    }

    @Test
    void apiRunsListsAndRefusesASecondRunWhileOneIsInProgress() throws Exception {
        BANK.transfer("ACC-1", "ACC-2", "1.00", OLD);   // no event: one MISSING_EVENT

        jdbc.update("INSERT INTO recon_runs (trigger, status) VALUES ('SCHEDULED', 'RUNNING')");
        var conflict = mvc.perform(post("/api/v1/reconciliation/run")).andReturn().getResponse();
        assertThat(conflict.getStatus()).isEqualTo(409);
        assertThat(conflict.getContentAsString()).contains("RECON_RUN_IN_PROGRESS");
        jdbc.update("UPDATE recon_runs SET status = 'FAILED', finished_at = now() WHERE status = 'RUNNING'");

        var ok = mvc.perform(post("/api/v1/reconciliation/run")).andReturn().getResponse();
        assertThat(ok.getStatus()).isEqualTo(200);
        assertThat(json.readTree(ok.getContentAsString()).get("status").asText()).isEqualTo("COMPLETED");

        JsonNode runs = getJson("/api/v1/reconciliation/runs");
        assertThat(runs).hasSize(2);
        assertThat(runs.get(0).get("trigger").asText()).isEqualTo("MANUAL");   // newest first
        assertThat(getJson("/api/v1/reconciliation/discrepancies?status=OPEN")).hasSize(1);
        assertThat(getJson("/api/v1/reconciliation/discrepancies?status=RESOLVED")).isEmpty();
        assertThat(mvc.perform(get("/api/v1/reconciliation/discrepancies?status=NOPE")).andReturn().getResponse().getStatus())
                .isEqualTo(400);
        assertThat(mvc.perform(get("/actuator/health")).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    // ---- helpers ----

    private Discrepancy onlyOpen() {
        List<Discrepancy> open = discrepancies.find(DiscrepancyStatus.OPEN, 100);
        assertThat(open).hasSize(1);
        return open.get(0);
    }

    private double runs(String status) {
        return metrics.get("recon.runs").tag("status", status).counter().count();
    }

    private double open(DiscrepancyType type) {
        return metrics.get("recon.discrepancies.open").tag("type", type.name()).gauge().value();
    }

    private double duplicates() {
        return metrics.get("recon.events.duplicate").counter().count();
    }

    private JsonNode getJson(String url) throws Exception {
        var res = mvc.perform(get(url)).andReturn().getResponse();
        assertThat(res.getStatus()).as(url).isEqualTo(200);
        return json.readTree(res.getContentAsString());
    }

    private void publishAndAwait(long transferId, String from, String to, String amount, Long journalEntryId) throws Exception {
        UUID eventId = UUID.randomUUID();
        publish(eventId, transferId, from, to, amount, journalEntryId);
        await().atMost(Duration.ofSeconds(60)).until(() -> events.countByEventId(eventId) == 1);
    }

    /** The message banking-service's outbox would publish (key = from account, eventId/correlationId headers). */
    private void publish(UUID eventId, long transferId, String from, String to, String amount, Long journalEntryId) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId.toString());
        payload.put("transferId", transferId);
        payload.put("fromAccount", from);
        payload.put("toAccount", to);
        payload.put("amount", amount);
        payload.put("currency", "USD");
        payload.put("journalEntryId", journalEntryId);
        payload.put("correlationId", "it-" + transferId);
        payload.put("occurredAt", Instant.now().toString());
        var record = new ProducerRecord<>(Topics.TRANSFERS_COMPLETED, from, json.writeValueAsString(payload));
        record.headers().add("eventId", eventId.toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("correlationId", ("it-" + transferId).getBytes(StandardCharsets.UTF_8));
        kafka.send(record).get();
    }

    /** banking-service as the tests want it to be: its transfers, ledger summary, and whether it is reachable. */
    static class FakeBanking extends Dispatcher {

        record Transfer(long id, String fromAccount, String toAccount, BigDecimal amount, long journalEntryId,
                        Instant completedAt) {
        }

        final ObjectMapper mapper = new ObjectMapper();
        final List<Transfer> transfers = new CopyOnWriteArrayList<>();
        final Map<Long, String> statusById = new ConcurrentHashMap<>();
        final List<Map<String, Object>> accounts = new CopyOnWriteArrayList<>();
        volatile String totalDebits;
        volatile String totalCredits;
        volatile boolean down;
        volatile String lastCorrelationId;

        void reset() {
            transfers.clear();
            statusById.clear();
            accounts.clear();
            totalDebits = "0.00";
            totalCredits = "0.00";
            down = false;
            lastCorrelationId = null;
        }

        long transfer(String from, String to, String amount, Instant completedAt) {
            long id = IDS.incrementAndGet();
            transfers.add(new Transfer(id, from, to, new BigDecimal(amount), 50_000 + id, completedAt));
            statusById.put(id, "COMPLETED");
            return id;
        }

        long journalOf(long transferId) {
            return 50_000 + transferId;
        }

        void account(String number, String balance, String ledgerBalance) {
            accounts.add(Map.of("accountNumber", number, "balance", new BigDecimal(balance),
                    "ledgerBalance", new BigDecimal(ledgerBalance)));
        }

        @Override
        public MockResponse dispatch(RecordedRequest request) {
            if (down) {
                return new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START);
            }
            lastCorrelationId = request.getHeader("X-Correlation-Id");
            var url = request.getRequestUrl();
            String path = url.encodedPath();
            try {
                if (path.equals("/api/v1/reconciliation/transfers")) {
                    Instant to = Instant.parse(url.queryParameter("to"));
                    int page = Integer.parseInt(url.queryParameter("page"));
                    int size = Integer.parseInt(url.queryParameter("size"));
                    List<Transfer> all = new ArrayList<>(transfers.stream().filter(t -> t.completedAt().isBefore(to)).toList());
                    all.sort(Comparator.comparingLong(Transfer::id));
                    List<Map<String, Object>> content = new ArrayList<>();
                    for (Transfer t : all.subList(Math.min(page * size, all.size()), Math.min((page + 1) * size, all.size()))) {
                        content.add(Map.of("id", t.id(), "fromAccount", t.fromAccount(), "toAccount", t.toAccount(),
                                "amount", t.amount(), "journalEntryId", t.journalEntryId(), "completedAt", t.completedAt().toString()));
                    }
                    return ok(Map.of("content", content, "page", page, "size", size, "totalElements", all.size(),
                            "totalPages", (all.size() + size - 1) / size));
                }
                if (path.equals("/api/v1/reconciliation/ledger-summary")) {
                    return ok(Map.of("totalDebits", new BigDecimal(totalDebits), "totalCredits", new BigDecimal(totalCredits),
                            "balanced", totalDebits.equals(totalCredits), "accounts", accounts));
                }
                if (path.startsWith("/api/v1/transfers/")) {
                    long id = Long.parseLong(path.substring("/api/v1/transfers/".length()));
                    String status = statusById.get(id);
                    return status == null
                            ? new MockResponse().setResponseCode(404).setHeader("Content-Type", "application/problem+json")
                                    .setBody("{\"title\":\"Transfer not found\",\"status\":404}")
                            : ok(Map.of("id", id, "status", status));
                }
                return new MockResponse().setResponseCode(404);
            } catch (Exception e) {
                return new MockResponse().setResponseCode(500).setBody(e.toString());
            }
        }

        private MockResponse ok(Object body) throws Exception {
            return new MockResponse().setHeader("Content-Type", "application/json").setBody(mapper.writeValueAsString(body));
        }
    }
}
