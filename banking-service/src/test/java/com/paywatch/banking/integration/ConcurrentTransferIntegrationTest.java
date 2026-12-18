package com.paywatch.banking.integration;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.domain.TransferStatus;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.service.LedgerService;
import com.paywatch.banking.service.TransferService;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** 50 transfers at once between 4 accounts, in both directions, so lock ordering really matters. */
class ConcurrentTransferIntegrationTest extends AbstractIntegrationTest {

    private static final int TRANSFERS = 50;

    @Autowired
    TransferService transferService;
    @Autowired
    LedgerService ledger;

    @Test
    void parallelTransfersNeverLoseMoneyNeverGoNegativeAndStayBalanced() throws Exception {
        List<Account> accts = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            accts.add(newAccount("1000.00"));
        }
        BigDecimal totalBefore = total(accts);

        ExecutorService pool = Executors.newFixedThreadPool(TRANSFERS);
        CountDownLatch go = new CountDownLatch(1);
        Random random = new Random(42);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < TRANSFERS; i++) {
            int fromIdx = random.nextInt(accts.size());
            int toIdx = (fromIdx + 1 + random.nextInt(accts.size() - 1)) % accts.size();   // always different
            BigDecimal amount = BigDecimal.valueOf(100 + random.nextInt(900), 2).multiply(BigDecimal.TEN); // 10.00 .. 99.90
            TransferRequest req = new TransferRequest(accts.get(fromIdx).getAccountNumber(),
                    accts.get(toIdx).getAccountNumber(), amount, null);
            String correlationId = "conc-" + i;
            results.add(pool.submit(() -> {
                MDC.put("correlationId", correlationId);
                go.await();                                   // release all threads at the same moment
                try {
                    Transfer t = transferService.transfer(req);
                    return t.getStatus().name();
                } catch (BusinessRejectionException e) {
                    return "REJECTED";
                } finally {
                    MDC.clear();
                }
            }));
        }
        go.countDown();

        int completed = 0;
        for (Future<String> f : results) {
            String outcome = f.get(60, TimeUnit.SECONDS);   // a deadlock would time out here
            assertThat(outcome).isIn(TransferStatus.COMPLETED.name(), "REJECTED");   // never FAILED
            if (outcome.equals("COMPLETED")) {
                completed++;
            }
        }
        pool.shutdown();

        assertThat(completed).isGreaterThan(0);
        for (Account a : accts) {
            assertThat(balanceOf(a)).isGreaterThanOrEqualTo(BigDecimal.ZERO);
        }
        assertThat(total(accts)).isEqualByComparingTo(totalBefore);
        assertThat(ledger.trialBalance().balanced()).isTrue();
    }

    private BigDecimal total(List<Account> accts) {
        return accts.stream().map(this::balanceOf).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
