package com.paywatch.banking.service;

import com.paywatch.banking.common.Money;
import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.AccountStatus;
import com.paywatch.banking.domain.Direction;
import com.paywatch.banking.domain.EntryType;
import com.paywatch.banking.domain.GlAccount;
import com.paywatch.banking.domain.JournalEntry;
import com.paywatch.banking.dto.DepositResponse;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.OperationFailedException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.logging.TransactionEventLogger;
import com.paywatch.banking.repository.AccountRepository;
import com.paywatch.banking.repository.GlAccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;

import static com.paywatch.banking.service.LedgerService.LineSpec;

/** Cash deposit: DR 1000 Cash/Settlement, CR customer account. */
@Service
public class DepositService {

    private static final Logger log = LoggerFactory.getLogger(DepositService.class);
    private static final String CASH_GL_CODE = "1000";

    private final AccountRepository accounts;
    private final GlAccountRepository glAccounts;
    private final LedgerService ledger;
    private final TransactionTemplate tx;
    private final TransactionEventLogger txEvents;

    public DepositService(AccountRepository accounts, GlAccountRepository glAccounts, LedgerService ledger,
                          TransactionTemplate tx, TransactionEventLogger txEvents) {
        this.accounts = accounts;
        this.glAccounts = glAccounts;
        this.ledger = ledger;
        this.tx = tx;
        this.txEvents = txEvents;
    }

    public DepositResponse deposit(String accountNumber, BigDecimal amount, String note) {
        long start = System.nanoTime();
        log.info("event=DEPOSIT_REQUESTED account={} amount={}", accountNumber, plain(amount));
        txEvents.log("DEPOSIT_REQUESTED", null, accountNumber, amount, "REQUESTED", null, null);
        try {
            DepositResponse response = tx.execute(status -> doDeposit(accountNumber, amount, note));
            long ms = elapsedMs(start);
            log.info("event=DEPOSIT_COMPLETED account={} amount={} journalEntryId={} balanceAfter={} durationMs={}",
                    accountNumber, response.amount(), response.journalEntryId(), response.balanceAfter(), ms);
            txEvents.log("DEPOSIT_COMPLETED", null, accountNumber, response.amount(), "COMPLETED", null, ms);
            return response;
        } catch (BusinessRejectionException e) {
            long ms = elapsedMs(start);
            String reason = e.getReason() + ": " + e.getMessage();
            log.warn("event=DEPOSIT_REJECTED account={} amount={} reason={}", accountNumber, plain(amount), reason);
            txEvents.log("DEPOSIT_REJECTED", null, accountNumber, amount, "REJECTED", reason, ms);
            throw e;
        } catch (RuntimeException e) {
            long ms = elapsedMs(start);
            log.error("event=DEPOSIT_FAILED account={} amount={} transactionRolledBack=true",
                    accountNumber, plain(amount), e);
            txEvents.log("DEPOSIT_FAILED", null, accountNumber, amount, "FAILED", e.getClass().getSimpleName(), ms);
            throw new OperationFailedException("Deposit failed and was rolled back", null, e);
        }
    }

    private DepositResponse doDeposit(String accountNumber, BigDecimal amount, String note) {
        if (!Money.isValidAmount(amount)) {
            throw new BusinessRejectionException(RejectReason.INVALID_AMOUNT,
                    "amount must be positive with at most 2 decimals");
        }
        BigDecimal money = Money.normalize(amount);
        Account account = accounts.findByAccountNumberForUpdate(accountNumber)
                .orElseThrow(() -> AccountService.unknown(accountNumber));
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new BusinessRejectionException(RejectReason.ACCOUNT_NOT_ACTIVE,
                    "Account " + accountNumber + " is " + account.getStatus());
        }
        GlAccount cash = glAccounts.findByCode(CASH_GL_CODE)
                .orElseThrow(() -> new IllegalStateException("GL account " + CASH_GL_CODE + " is missing"));

        String description = (note == null || note.isBlank()) ? "Cash deposit" : "Cash deposit: " + note.trim();
        JournalEntry entry = ledger.postEntry(EntryType.DEPOSIT, description, List.of(
                LineSpec.onGl(Direction.DEBIT, money, cash.getId()),
                LineSpec.onAccount(Direction.CREDIT, money, account.getId())));
        account.credit(money);
        accounts.flush();
        return new DepositResponse(entry.getId(), accountNumber, money, account.getBalance());
    }

    private static String plain(BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
