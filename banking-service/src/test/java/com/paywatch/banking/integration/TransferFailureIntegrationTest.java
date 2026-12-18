package com.paywatch.banking.integration;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.EntryType;
import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.domain.TransferStatus;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.exception.OperationFailedException;
import com.paywatch.banking.repository.JournalEntryRepository;
import com.paywatch.banking.repository.JournalLineRepository;
import com.paywatch.banking.repository.TransferRepository;
import com.paywatch.banking.service.LedgerService;
import com.paywatch.banking.service.TransferService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/** Forces a crash AFTER the journal entry was inserted, and proves nothing partial is left behind. */
class TransferFailureIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    TransferService transferService;
    @Autowired
    TransferRepository transfers;
    @Autowired
    JournalLineRepository lines;
    @Autowired
    JournalEntryRepository entries;
    @SpyBean
    LedgerService ledger;
    @Autowired
    TransactionTemplate tx;

    @AfterEach
    void clear() {
        MDC.clear();
    }

    @Test
    void crashAfterJournalPostedRollsEverythingBackButKeepsAFailedRecord() {
        Account a = newAccount("500.00");
        Account b = newAccount("0.00");
        long linesA = lines.countByAccountId(a.getId());
        long linesB = lines.countByAccountId(b.getId());
        String correlationId = "it-" + UUID.randomUUID();
        MDC.put("correlationId", correlationId);

        // Stubbed inside a transaction only because postEntry is MANDATORY and the spy sits behind the transaction proxy
        tx.executeWithoutResult(s -> doAnswer(invocation -> {
            invocation.callRealMethod();   // the entry and its lines really are inserted...
            throw new IllegalStateException("simulated crash after journal insert");   // ...then we crash
        }).when(ledger).postEntry(any(EntryType.class), any(), any()));

        Throwable thrown = catchThrowable(() -> transferService.transfer(
                new TransferRequest(a.getAccountNumber(), b.getAccountNumber(), new BigDecimal("200.00"), null)));

        assertThat(thrown).isInstanceOf(OperationFailedException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class);
        // no partial data: no journal entry, no lines, no balance change
        assertThat(entries.countByCorrelationId(correlationId)).isZero();
        assertThat(lines.countByAccountId(a.getId())).isEqualTo(linesA);
        assertThat(lines.countByAccountId(b.getId())).isEqualTo(linesB);
        assertThat(balanceOf(a)).isEqualByComparingTo("500.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("0.00");
        // but the attempt itself was recorded, in its own transaction
        List<Transfer> attempts = transfers.findByCorrelationId(correlationId);
        assertThat(attempts).hasSize(1);
        assertThat(attempts.get(0).getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(attempts.get(0).getFailureReason()).contains("IllegalStateException");
        assertThat(attempts.get(0).getJournalEntryId()).isNull();
        assertThat(ledger.trialBalance().balanced()).isTrue();
    }
}
