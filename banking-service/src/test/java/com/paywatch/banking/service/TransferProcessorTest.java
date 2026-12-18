package com.paywatch.banking.service;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.Direction;
import com.paywatch.banking.domain.EntryType;
import com.paywatch.banking.domain.JournalEntry;
import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.domain.TransferStatus;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.outbox.OutboxWriter;
import com.paywatch.banking.repository.AccountRepository;
import com.paywatch.banking.repository.TransferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransferProcessorTest {

    private AccountRepository accounts;
    private LedgerService ledger;
    private TransferRepository transfers;
    private OutboxWriter outbox;
    private TransferProcessor processor;

    @BeforeEach
    void setUp() {
        accounts = mock(AccountRepository.class);
        ledger = mock(LedgerService.class);
        transfers = mock(TransferRepository.class);
        outbox = mock(OutboxWriter.class);
        processor = new TransferProcessor(accounts, ledger, transfers, outbox);
        when(transfers.save(any(Transfer.class))).thenAnswer(inv -> inv.getArgument(0));
        when(ledger.postEntry(any(), any(), any())).thenAnswer(inv -> new JournalEntry(EntryType.TRANSFER, "t", null)
                .withLine(Direction.DEBIT, new BigDecimal("1.00"), 1L, null)
                .withLine(Direction.CREDIT, new BigDecimal("1.00"), 2L, null));
    }

    private Account account(long id, String number, String currency, String balance) {
        Account a = new Account(number, 100L, currency);
        ReflectionTestUtils.setField(a, "id", id);
        a.credit(new BigDecimal(balance));
        when(accounts.findIdByAccountNumber(number)).thenReturn(Optional.of(id));
        when(accounts.findByIdForUpdate(id)).thenReturn(Optional.of(a));
        return a;
    }

    private BusinessRejectionException rejection(String from, String to, String amount) {
        Throwable t = org.assertj.core.api.Assertions.catchThrowable(
                () -> processor.process(from, to, new BigDecimal(amount), null, null, null));
        assertThat(t).isInstanceOf(BusinessRejectionException.class);
        return (BusinessRejectionException) t;
    }

    @Test
    void successfulTransferMovesMoneyAndPostsABalancedEntry() {
        Account a = account(1, "ACC-1", "USD", "100.00");
        Account b = account(2, "ACC-2", "USD", "5.00");

        Transfer t = processor.process("ACC-1", "ACC-2", new BigDecimal("40"), "rent", null, null);

        assertThat(t.getStatus()).isEqualTo(TransferStatus.COMPLETED);
        assertThat(t.getAmount()).isEqualByComparingTo("40.00");
        assertThat(a.getBalance()).isEqualByComparingTo("60.00");
        assertThat(b.getBalance()).isEqualByComparingTo("45.00");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerService.LineSpec>> lines = ArgumentCaptor.forClass(List.class);
        verify(ledger).postEntry(eq(EntryType.TRANSFER), any(), lines.capture());
        assertThat(lines.getValue()).containsExactly(
                LedgerService.LineSpec.onAccount(Direction.DEBIT, new BigDecimal("40.00"), 1L),
                LedgerService.LineSpec.onAccount(Direction.CREDIT, new BigDecimal("40.00"), 2L));
        verify(outbox).transferCompleted(t, "USD");   // exactly one outbox event, same transaction
    }

    @Test
    void locksAccountsLowestIdFirstRegardlessOfTransferDirection() {
        account(7, "ACC-HIGH", "USD", "100.00");
        account(3, "ACC-LOW", "USD", "100.00");

        processor.process("ACC-HIGH", "ACC-LOW", new BigDecimal("1.00"), null, null, null);

        InOrder order = inOrder(accounts);
        order.verify(accounts).findByIdForUpdate(3L);
        order.verify(accounts).findByIdForUpdate(7L);
    }

    @Test
    void insufficientFundsIsRejectedAndNothingIsPosted() {
        Account a = account(1, "ACC-1", "USD", "10.00");
        account(2, "ACC-2", "USD", "0.00");

        BusinessRejectionException e = rejection("ACC-1", "ACC-2", "10.01");

        assertThat(e.getReason()).isEqualTo(RejectReason.INSUFFICIENT_FUNDS);
        assertThat(a.getBalance()).isEqualByComparingTo("10.00");
        verify(ledger, never()).postEntry(any(), any(), any());
        verify(transfers, never()).save(any());
        verify(outbox, never()).transferCompleted(any(), any());
    }

    @Test
    void exactBalanceCanBeTransferred() {
        Account a = account(1, "ACC-1", "USD", "10.00");
        account(2, "ACC-2", "USD", "0.00");

        processor.process("ACC-1", "ACC-2", new BigDecimal("10.00"), null, null, null);

        assertThat(a.getBalance()).isEqualByComparingTo("0.00");
    }

    @Test
    void invalidAmountsAreRejectedBeforeAnyLookup() {
        for (String bad : new String[]{"0", "-5.00", "1.234"}) {
            assertThat(rejection("ACC-1", "ACC-2", bad).getReason()).isEqualTo(RejectReason.INVALID_AMOUNT);
        }
        verify(accounts, never()).findIdByAccountNumber(any());
    }

    @Test
    void sameAccountIsRejected() {
        assertThat(rejection("ACC-1", "ACC-1", "5.00").getReason()).isEqualTo(RejectReason.SAME_ACCOUNT);
    }

    @Test
    void unknownAccountIsRejected() {
        account(1, "ACC-1", "USD", "10.00");
        when(accounts.findIdByAccountNumber("ACC-404")).thenReturn(Optional.empty());

        assertThat(rejection("ACC-1", "ACC-404", "5.00").getReason()).isEqualTo(RejectReason.UNKNOWN_ACCOUNT);
        assertThat(rejection("ACC-404", "ACC-1", "5.00").getReason()).isEqualTo(RejectReason.UNKNOWN_ACCOUNT);
    }

    @Test
    void differentCurrenciesAreRejected() {
        account(1, "ACC-1", "USD", "10.00");
        account(2, "ACC-2", "EUR", "10.00");

        assertThat(rejection("ACC-1", "ACC-2", "5.00").getReason()).isEqualTo(RejectReason.CURRENCY_MISMATCH);
    }

    @Test
    void inactiveAccountIsRejected() {
        Account a = account(1, "ACC-1", "USD", "10.00");
        account(2, "ACC-2", "USD", "10.00");
        ReflectionTestUtils.setField(a, "status", com.paywatch.banking.domain.AccountStatus.FROZEN);

        assertThat(rejection("ACC-1", "ACC-2", "5.00").getReason()).isEqualTo(RejectReason.ACCOUNT_NOT_ACTIVE);
    }

    @Test
    void ledgerFailureIsNotSwallowed() {
        account(1, "ACC-1", "USD", "10.00");
        account(2, "ACC-2", "USD", "10.00");
        when(ledger.postEntry(any(), any(), any())).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> processor.process("ACC-1", "ACC-2", new BigDecimal("5.00"), null, null, null))
                .isInstanceOf(IllegalStateException.class);
    }
}
