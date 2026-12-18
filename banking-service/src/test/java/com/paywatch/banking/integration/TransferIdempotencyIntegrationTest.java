package com.paywatch.banking.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.EntryType;
import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.domain.TransferStatus;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.exception.DuplicateIdempotencyKeyException;
import com.paywatch.banking.idempotency.IdempotencyStore;
import com.paywatch.banking.idempotency.RequestHash;
import com.paywatch.banking.repository.JournalLineRepository;
import com.paywatch.banking.repository.TransferRepository;
import com.paywatch.banking.service.LedgerService;
import com.paywatch.banking.service.TransferService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@AutoConfigureMockMvc
class TransferIdempotencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    StringRedisTemplate redis;
    @Autowired
    TransferRepository transfers;
    @Autowired
    JournalLineRepository lines;
    @Autowired
    TransferService transferService;
    @Autowired
    TransactionTemplate tx;
    @SpyBean
    LedgerService ledger;   // behaves normally unless a test stubs it

    private MvcResult postTransfer(String key, Account from, Account to, String amount) throws Exception {
        var request = post("/api/v1/transfers")
                .header("Authorization", adminBearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccount\":\"%s\",\"toAccount\":\"%s\",\"amount\":%s,\"note\":\"idem test\"}"
                        .formatted(from.getAccountNumber(), to.getAccountNumber(), amount));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mvc.perform(request).andReturn();
    }

    private JsonNode body(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString());
    }

    private static String newKey() {
        return "test-" + UUID.randomUUID();
    }

    @Test
    void missingOrTooLongKeyIsRejectedWith400() throws Exception {
        Account a = newAccount("10.00");
        Account b = newAccount("0.00");

        MvcResult missing = postTransfer(null, a, b, "1.00");
        MvcResult tooLong = postTransfer("k".repeat(65), a, b, "1.00");

        assertThat(missing.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(missing).get("reason").asText()).isEqualTo("INVALID_IDEMPOTENCY_KEY");
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(400);
        assertThat(balanceOf(a)).isEqualByComparingTo("10.00");
    }

    // (a)
    @Test
    void sameKeyTwiceGivesOneJournalEntryAndTheSameTransferId() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        long linesBefore = lines.countByAccountId(a.getId());
        String key = newKey();

        MvcResult first = postTransfer(key, a, b, "40.00");
        MvcResult second = postTransfer(key, a, b, "40");   // same amount, written differently

        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(first.getResponse().getHeader("Idempotent-Replay")).isNull();
        assertThat(second.getResponse().getStatus()).isEqualTo(201);
        assertThat(second.getResponse().getHeader("Idempotent-Replay")).isEqualTo("true");
        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        assertThat(body(second).get("id").asLong()).isEqualTo(body(first).get("id").asLong());

        assertThat(lines.countByAccountId(a.getId())).isEqualTo(linesBefore + 1);   // one journal entry only
        assertThat(balanceOf(a)).isEqualByComparingTo("60.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("40.00");
        Transfer row = transfers.findById(body(first).get("id").asLong()).orElseThrow();
        assertThat(row.getIdempotencyKey()).isEqualTo(key);
        assertThat(row.getRequestHash()).hasSize(64);
    }

    // (b)
    @Test
    void sameKeyWithDifferentAmountIs422() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        String key = newKey();

        postTransfer(key, a, b, "10.00");
        MvcResult reused = postTransfer(key, a, b, "11.00");

        assertThat(reused.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(reused).get("reason").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(transfers.findByIdempotencyKey(key)).hasSize(1);
        assertThat(balanceOf(a)).isEqualByComparingTo("90.00");
    }

    @Test
    void businessRejectionIsStoredAndReplayed() throws Exception {
        Account a = newAccount("5.00");
        Account b = newAccount("0.00");
        String key = newKey();

        MvcResult first = postTransfer(key, a, b, "50.00");
        MvcResult second = postTransfer(key, a, b, "50.00");

        assertThat(first.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(first).get("reason").asText()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(second.getResponse().getStatus()).isEqualTo(422);
        assertThat(second.getResponse().getHeader("Idempotent-Replay")).isEqualTo("true");
        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        List<Transfer> rows = transfers.findByIdempotencyKey(key);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatus()).isEqualTo(TransferStatus.REJECTED);
        assertThat(rows.get(0).getRequestHash()).isNotNull();   // written by the REQUIRES_NEW recorder
    }

    // (c)
    @Test
    void twentyParallelRequestsWithTheSameKeyCreateExactlyOneTransfer() throws Exception {
        Account a = newAccount("1000.00");
        Account b = newAccount("0.00");
        String key = newKey();

        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                return postTransfer(key, a, b, "25.00");
            }));
        }
        go.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<MvcResult> f : futures) {
            MvcResult r = f.get(60, TimeUnit.SECONDS);
            statuses.add(r.getResponse().getStatus());
            if (r.getResponse().getStatus() == 409) {
                assertThat(r.getResponse().getHeader("Retry-After")).isEqualTo("1");
            }
        }
        pool.shutdown();

        assertThat(statuses).containsOnly(201, 409).contains(201);
        assertThat(transfers.findByIdempotencyKey(key)).hasSize(1);
        assertThat(balanceOf(a)).isEqualByComparingTo("975.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("25.00");
    }

    // (d)
    @Test
    void afterRedisIsFlushedTheDatabaseStillReplaysTheResult() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        String key = newKey();

        MvcResult first = postTransfer(key, a, b, "30.00");
        redis.getRequiredConnectionFactory().getConnection().serverCommands().flushAll();
        assertThat(redis.hasKey(IdempotencyStore.redisKey(key))).isFalse();

        MvcResult second = postTransfer(key, a, b, "30.00");

        assertThat(second.getResponse().getStatus()).isEqualTo(201);
        assertThat(second.getResponse().getHeader("Idempotent-Replay")).isEqualTo("true");
        assertThat(body(second).get("id").asLong()).isEqualTo(body(first).get("id").asLong());
        assertThat(balanceOf(a)).isEqualByComparingTo("70.00");
        assertThat(transfers.findByIdempotencyKey(key)).hasSize(1);
        assertThat(redis.hasKey(IdempotencyStore.redisKey(key))).isTrue();   // re-warmed
    }

    // (d) the last line of defence: two requests that both got past Redis and the DB pre-check
    @Test
    void uniqueIndexStopsADuplicateThatSlippedPastRedis() {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        String key = newKey();
        TransferRequest req = new TransferRequest(a.getAccountNumber(), b.getAccountNumber(), new BigDecimal("20.00"), null);
        String hash = RequestHash.of(req.fromAccount(), req.toAccount(), req.amount());

        transferService.transfer(req, key, hash);
        Throwable second = catchThrowable(() -> transferService.transfer(req, key, hash));

        assertThat(second).isInstanceOf(DuplicateIdempotencyKeyException.class);
        assertThat(balanceOf(a)).isEqualByComparingTo("80.00");   // the second journal entry was rolled back
        assertThat(transfers.findByIdempotencyKey(key)).hasSize(1);
    }

    // (e)
    @Test
    void failedTransferFreesTheKeySoTheClientCanRetry() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        String key = newKey();
        // postEntry is MANDATORY and the spy sits behind the transaction proxy, so stub it inside a transaction
        tx.executeWithoutResult(s -> doAnswer(inv -> {
            throw new IllegalStateException("simulated ledger crash");
        }).when(ledger).postEntry(any(EntryType.class), any(), any()));

        MvcResult failed;
        try {
            failed = postTransfer(key, a, b, "10.00");
        } finally {
            Mockito.reset(ledger);
        }
        assertThat(failed.getResponse().getStatus()).isEqualTo(500);
        assertThat(redis.hasKey(IdempotencyStore.redisKey(key))).isFalse();

        MvcResult retry = postTransfer(key, a, b, "10.00");

        assertThat(retry.getResponse().getStatus()).isEqualTo(201);
        assertThat(retry.getResponse().getHeader("Idempotent-Replay")).isNull();
        assertThat(balanceOf(a)).isEqualByComparingTo("90.00");
        assertThat(transfers.findByIdempotencyKey(key)).extracting(Transfer::getStatus)
                .containsExactlyInAnyOrder(TransferStatus.FAILED, TransferStatus.COMPLETED);
    }
}
