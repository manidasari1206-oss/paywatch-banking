package com.paywatch.banking.integration;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.domain.TransferStatus;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.repository.JournalEntryRepository;
import com.paywatch.banking.repository.JournalLineRepository;
import com.paywatch.banking.repository.TransferRepository;
import com.paywatch.banking.service.LedgerService;
import com.paywatch.banking.service.TransferService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class TransferIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    TransferService transferService;
    @Autowired
    TransferRepository transfers;
    @Autowired
    JournalLineRepository lines;
    @Autowired
    JournalEntryRepository entries;
    @Autowired
    LedgerService ledger;

    private String correlationId;

    @BeforeEach
    void setCorrelationId() {
        correlationId = "it-" + UUID.randomUUID();
        MDC.put("correlationId", correlationId);
    }

    @AfterEach
    void clearCorrelationId() {
        MDC.clear();
    }

    private TransferRequest request(Account from, Account to, String amount) {
        return new TransferRequest(from.getAccountNumber(), to.getAccountNumber(), new BigDecimal(amount), "test");
    }

    @Test
    void successfulTransferMovesMoneyAndKeepsTheTrialBalanceBalanced() {
        Account a = newAccount("1000.00");
        Account b = newAccount("50.00");

        Transfer t = transferService.transfer(request(a, b, "300.50"));

        assertThat(t.getStatus()).isEqualTo(TransferStatus.COMPLETED);
        assertThat(t.getJournalEntryId()).isNotNull();
        assertThat(balanceOf(a)).isEqualByComparingTo("699.50");
        assertThat(balanceOf(b)).isEqualByComparingTo("350.50");
        // 1 deposit line + 1 transfer line on each side
        assertThat(lines.countByAccountId(a.getId())).isEqualTo(2);
        assertThat(lines.countByAccountId(b.getId())).isEqualTo(2);
        assertThat(ledger.trialBalance().balanced()).isTrue();
        assertThat(transferService.get(t.getId()).getStatus()).isEqualTo(TransferStatus.COMPLETED);
    }

    @Test
    void insufficientFundsLeavesARejectedRowButNoLedgerLinesAndNoBalanceChange() {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        long linesA = lines.countByAccountId(a.getId());
        long linesB = lines.countByAccountId(b.getId());
        long entriesBefore = entries.count();

        Throwable thrown = catchThrowable(() -> transferService.transfer(request(a, b, "100.01")));

        assertThat(thrown).isInstanceOf(BusinessRejectionException.class);
        BusinessRejectionException rejection = (BusinessRejectionException) thrown;
        assertThat(rejection.getReason()).isEqualTo(RejectReason.INSUFFICIENT_FUNDS);

        // the attempt survived the rollback...
        Transfer saved = transfers.findById(rejection.getTransferId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(TransferStatus.REJECTED);
        assertThat(saved.getFailureReason()).startsWith("INSUFFICIENT_FUNDS");
        assertThat(saved.getJournalEntryId()).isNull();
        assertThat(saved.getCorrelationId()).isEqualTo(correlationId);
        // ...but nothing else changed
        assertThat(balanceOf(a)).isEqualByComparingTo("100.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("0.00");
        assertThat(lines.countByAccountId(a.getId())).isEqualTo(linesA);
        assertThat(lines.countByAccountId(b.getId())).isEqualTo(linesB);
        assertThat(entries.count()).isEqualTo(entriesBefore);
        assertThat(ledger.trialBalance().balanced()).isTrue();
    }

    @Test
    void unknownAccountIsRecordedAsRejected() {
        Account a = newAccount("10.00");

        Throwable thrown = catchThrowable(() -> transferService.transfer(
                new TransferRequest(a.getAccountNumber(), "ACC-999999", new BigDecimal("1.00"), null)));

        assertThat(thrown).isInstanceOf(BusinessRejectionException.class);
        List<Transfer> attempts = transfers.findByCorrelationId(correlationId);
        assertThat(attempts).hasSize(1);
        assertThat(attempts.get(0).getStatus()).isEqualTo(TransferStatus.REJECTED);
        assertThat(attempts.get(0).getFailureReason()).startsWith("UNKNOWN_ACCOUNT");
    }

    @Test
    void invalidAmountIsRecordedAsRejectedEvenWhenItCannotBeStored() {
        Account a = newAccount("10.00");
        Account b = newAccount("0.00");

        assertThat(catchThrowable(() -> transferService.transfer(request(a, b, "1.234"))))
                .isInstanceOf(BusinessRejectionException.class);
        assertThat(catchThrowable(() -> transferService.transfer(request(a, b, "-5.00"))))
                .isInstanceOf(BusinessRejectionException.class);

        List<Transfer> attempts = transfers.findByCorrelationId(correlationId);
        assertThat(attempts).hasSize(2).allSatisfy(t -> {
            assertThat(t.getStatus()).isEqualTo(TransferStatus.REJECTED);
            assertThat(t.getFailureReason()).startsWith("INVALID_AMOUNT");
        });
        assertThat(balanceOf(a)).isEqualByComparingTo("10.00");
    }
}
