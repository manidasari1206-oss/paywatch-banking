package com.paywatch.banking.service;

import com.paywatch.banking.common.CorrelationId;
import com.paywatch.banking.common.Money;
import com.paywatch.banking.domain.Direction;
import com.paywatch.banking.domain.EntryType;
import com.paywatch.banking.domain.JournalEntry;
import com.paywatch.banking.dto.TrialBalanceResponse;
import com.paywatch.banking.exception.UnbalancedEntryException;
import com.paywatch.banking.repository.JournalEntryRepository;
import com.paywatch.banking.repository.JournalLineRepository;
import com.paywatch.banking.repository.TrialBalanceTotals;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
public class LedgerService {

    /** One line of a journal entry, before it is saved. Exactly one of accountId / glAccountId is set. */
    public record LineSpec(Direction direction, BigDecimal amount, Long accountId, Long glAccountId) {

        public static LineSpec onAccount(Direction direction, BigDecimal amount, Long accountId) {
            return new LineSpec(direction, amount, accountId, null);
        }

        public static LineSpec onGl(Direction direction, BigDecimal amount, Long glAccountId) {
            return new LineSpec(direction, amount, null, glAccountId);
        }
    }

    private final JournalEntryRepository entries;
    private final JournalLineRepository lines;

    public LedgerService(JournalEntryRepository entries, JournalLineRepository lines) {
        this.entries = entries;
        this.lines = lines;
    }

    /**
     * Saves a balanced journal entry. MANDATORY: it must join the caller's transaction, so the
     * ledger and the balances always commit or roll back together.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public JournalEntry postEntry(EntryType type, String description, List<LineSpec> specs) {
        validate(specs);
        JournalEntry entry = new JournalEntry(type, description, CorrelationId.current());
        for (LineSpec s : specs) {
            entry.withLine(s.direction(), s.amount(), s.accountId(), s.glAccountId());
        }
        return entries.save(entry);
    }

    private static void validate(List<LineSpec> specs) {
        if (specs == null || specs.size() < 2) {
            throw new UnbalancedEntryException("a journal entry needs at least 2 lines");
        }
        BigDecimal debits = BigDecimal.ZERO;
        BigDecimal credits = BigDecimal.ZERO;
        for (LineSpec s : specs) {
            if (!Money.isValidAmount(s.amount())) {
                throw new UnbalancedEntryException("line amount must be positive with at most 2 decimals");
            }
            if ((s.accountId() == null) == (s.glAccountId() == null)) {
                throw new UnbalancedEntryException("a line must point to exactly one account");
            }
            if (s.direction() == Direction.DEBIT) {
                debits = debits.add(s.amount());
            } else {
                credits = credits.add(s.amount());
            }
        }
        if (debits.compareTo(credits) != 0) {
            throw new UnbalancedEntryException("debits " + debits + " do not equal credits " + credits);
        }
    }

    @Transactional(readOnly = true)
    public TrialBalanceResponse trialBalance() {
        TrialBalanceTotals t = lines.totals();
        BigDecimal debits = t.getTotalDebits().setScale(2);
        BigDecimal credits = t.getTotalCredits().setScale(2);
        return new TrialBalanceResponse(debits, credits, debits.compareTo(credits) == 0);
    }
}
