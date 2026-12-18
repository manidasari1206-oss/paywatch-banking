package com.paywatch.banking.service;

import com.paywatch.banking.common.Money;
import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.AccountStatus;
import com.paywatch.banking.domain.Direction;
import com.paywatch.banking.domain.EntryType;
import com.paywatch.banking.domain.JournalEntry;
import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.outbox.OutboxWriter;
import com.paywatch.banking.repository.AccountRepository;
import com.paywatch.banking.repository.TransferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.paywatch.banking.service.LedgerService.LineSpec;

/**
 * The money-moving part of a transfer, in ONE transaction: validate, lock, check funds, post the
 * journal entry, update balances, save the COMPLETED transfer and its outbox event. Any exception rolls all of it back.
 * Recording of rejected/failed attempts happens outside, in TransferService.
 */
@Service
public class TransferProcessor {

    private static final Logger log = LoggerFactory.getLogger(TransferProcessor.class);

    private final AccountRepository accounts;
    private final LedgerService ledger;
    private final TransferRepository transfers;
    private final OutboxWriter outbox;

    public TransferProcessor(AccountRepository accounts, LedgerService ledger, TransferRepository transfers,
                             OutboxWriter outbox) {
        this.accounts = accounts;
        this.ledger = ledger;
        this.transfers = transfers;
        this.outbox = outbox;
    }

    @Transactional
    public Transfer process(String fromNumber, String toNumber, BigDecimal requested, String note,
                            String idempotencyKey, String requestHash) {
        // 1. Validate what we can without locking
        if (!Money.isValidAmount(requested)) {
            throw reject(RejectReason.INVALID_AMOUNT, "amount must be positive with at most 2 decimals");
        }
        if (fromNumber.equals(toNumber)) {
            throw reject(RejectReason.SAME_ACCOUNT, "source and destination must differ");
        }
        BigDecimal amount = Money.normalize(requested);
        Long fromId = accounts.findIdByAccountNumber(fromNumber)
                .orElseThrow(() -> AccountService.unknown(fromNumber));
        Long toId = accounts.findIdByAccountNumber(toNumber)
                .orElseThrow(() -> AccountService.unknown(toNumber));
        log.info("event=VALIDATION_PASSED from={} to={} amount={}", fromNumber, toNumber, amount);

        // 2. Lock both rows, lowest id first, so two opposite transfers can never wait on each other
        List<Long> lockOrder = List.of(Math.min(fromId, toId), Math.max(fromId, toId));
        Map<Long, Account> locked = new HashMap<>();
        for (Long id : lockOrder) {
            locked.put(id, accounts.findByIdForUpdate(id)
                    .orElseThrow(() -> new IllegalStateException("account " + id + " disappeared")));
        }
        Account from = locked.get(fromId);
        Account to = locked.get(toId);
        log.info("event=ACCOUNTS_LOCKED lockOrder={},{}", label(locked.get(lockOrder.get(0))), label(locked.get(lockOrder.get(1))));

        // 3. Checks that need the fresh, locked rows
        requireActive(from);
        requireActive(to);
        if (!from.getCurrency().equals(to.getCurrency())) {
            throw reject(RejectReason.CURRENCY_MISMATCH,
                    "cannot transfer from " + from.getCurrency() + " to " + to.getCurrency());
        }
        boolean enough = from.getBalance().compareTo(amount) >= 0;
        log.info("event=BALANCE_CHECKED account={} available={} required={} result={}",
                fromNumber, from.getBalance(), amount, enough ? "OK" : "INSUFFICIENT_FUNDS");
        if (!enough) {
            throw reject(RejectReason.INSUFFICIENT_FUNDS,
                    "available " + from.getBalance() + ", requested " + amount);
        }

        // 4. Ledger: DR source account, CR destination account
        JournalEntry entry = ledger.postEntry(EntryType.TRANSFER, "Transfer " + fromNumber + " -> " + toNumber, List.of(
                LineSpec.onAccount(Direction.DEBIT, amount, from.getId()),
                LineSpec.onAccount(Direction.CREDIT, amount, to.getId())));
        log.info("event=JOURNAL_POSTED journalEntryId={} debitTotal={} creditTotal={}",
                entry.getId(), entry.totalDebits(), entry.totalCredits());

        // 5. Balances
        BigDecimal fromBefore = from.getBalance();
        BigDecimal toBefore = to.getBalance();
        from.debit(amount);
        to.credit(amount);
        accounts.flush();
        log.info("event=BALANCES_UPDATED from={} before={} after={} to={} before={} after={}",
                fromNumber, fromBefore, from.getBalance(), toNumber, toBefore, to.getBalance());

        Transfer saved = transfers.save(Transfer.completed(fromNumber, toNumber, amount, note, entry.getId())
                .withIdempotency(idempotencyKey, requestHash));

        // 6. Outbox event, same transaction: committed together with the money movement or not at all
        outbox.transferCompleted(saved, from.getCurrency());
        return saved;
    }

    private static void requireActive(Account account) {
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw reject(RejectReason.ACCOUNT_NOT_ACTIVE,
                    "Account " + account.getAccountNumber() + " is " + account.getStatus());
        }
    }

    private static BusinessRejectionException reject(RejectReason reason, String message) {
        return new BusinessRejectionException(reason, message);
    }

    private static String label(Account a) {
        return a.getAccountNumber() + "(id=" + a.getId() + ")";
    }
}
