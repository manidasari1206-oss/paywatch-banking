package com.paywatch.banking.service;

import com.paywatch.banking.domain.Direction;
import com.paywatch.banking.domain.EntryType;
import com.paywatch.banking.domain.JournalEntry;
import com.paywatch.banking.exception.UnbalancedEntryException;
import com.paywatch.banking.repository.JournalEntryRepository;
import com.paywatch.banking.repository.JournalLineRepository;
import com.paywatch.banking.service.LedgerService.LineSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LedgerServiceTest {

    private JournalEntryRepository entries;
    private LedgerService ledger;

    @BeforeEach
    void setUp() {
        entries = mock(JournalEntryRepository.class);
        when(entries.save(any(JournalEntry.class))).thenAnswer(inv -> inv.getArgument(0));
        ledger = new LedgerService(entries, mock(JournalLineRepository.class));
    }

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void balancedEntryIsSaved() {
        JournalEntry e = ledger.postEntry(EntryType.DEPOSIT, "x", List.of(
                LineSpec.onGl(Direction.DEBIT, d("10.00"), 1L),
                LineSpec.onAccount(Direction.CREDIT, d("10.00"), 5L)));

        assertThat(e.totalDebits()).isEqualByComparingTo("10.00");
        assertThat(e.totalCredits()).isEqualByComparingTo("10.00");
        verify(entries).save(e);
    }

    @Test
    void splitEntryWithSeveralLinesIsAllowedWhenBalanced() {
        ledger.postEntry(EntryType.TRANSFER, "x", List.of(
                LineSpec.onAccount(Direction.DEBIT, d("10.00"), 1L),
                LineSpec.onAccount(Direction.CREDIT, d("9.00"), 2L),
                LineSpec.onGl(Direction.CREDIT, d("1.00"), 3L)));
    }

    @Test
    void unbalancedEntryIsRefused() {
        assertThatThrownBy(() -> ledger.postEntry(EntryType.TRANSFER, "x", List.of(
                LineSpec.onAccount(Direction.DEBIT, d("10.00"), 1L),
                LineSpec.onAccount(Direction.CREDIT, d("9.99"), 2L))))
                .isInstanceOf(UnbalancedEntryException.class);
        verify(entries, never()).save(any());
    }

    @Test
    void entryWithFewerThanTwoLinesIsRefused() {
        assertThatThrownBy(() -> ledger.postEntry(EntryType.TRANSFER, "x",
                List.of(LineSpec.onAccount(Direction.DEBIT, d("10.00"), 1L))))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    @Test
    void nonPositiveOrTooPreciseAmountsAreRefused() {
        for (String bad : new String[]{"0.00", "-1.00", "1.001"}) {
            assertThatThrownBy(() -> ledger.postEntry(EntryType.TRANSFER, "x", List.of(
                    LineSpec.onAccount(Direction.DEBIT, d(bad), 1L),
                    LineSpec.onAccount(Direction.CREDIT, d(bad), 2L))))
                    .isInstanceOf(UnbalancedEntryException.class);
        }
    }

    @Test
    void lineMustPointToExactlyOneAccount() {
        assertThatThrownBy(() -> ledger.postEntry(EntryType.TRANSFER, "x", List.of(
                new LineSpec(Direction.DEBIT, d("1.00"), 1L, 2L),
                LineSpec.onAccount(Direction.CREDIT, d("1.00"), 3L))))
                .isInstanceOf(UnbalancedEntryException.class);
    }
}
