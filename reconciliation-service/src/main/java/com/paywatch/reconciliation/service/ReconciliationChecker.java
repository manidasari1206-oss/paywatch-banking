package com.paywatch.reconciliation.service;

import com.paywatch.reconciliation.banking.BankingTransfer;
import com.paywatch.reconciliation.banking.LedgerSummary;
import com.paywatch.reconciliation.banking.TransferLookup;
import com.paywatch.reconciliation.domain.DiscrepancyType;
import com.paywatch.reconciliation.domain.Finding;
import com.paywatch.reconciliation.domain.ReceivedEvent;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongFunction;

/**
 * The comparison itself: no database, no HTTP of its own (the transfer lookup is passed in).
 * Input: banking's COMPLETED transfers (old enough), our received events, banking's ledger summary.
 */
@Component
public class ReconciliationChecker {

    public record Result(List<Finding> findings, int transfersChecked, int eventsChecked, int matched) {
    }

    public Result check(List<BankingTransfer> transfers, List<ReceivedEvent> events, LedgerSummary ledger,
                        LongFunction<Optional<TransferLookup>> lookupTransfer) {
        List<Finding> findings = new ArrayList<>();
        Map<Long, List<ReceivedEvent>> eventsByTransfer = new LinkedHashMap<>();
        for (ReceivedEvent e : events) {
            eventsByTransfer.computeIfAbsent(e.transferId(), k -> new ArrayList<>()).add(e);
        }

        // 1. Every COMPLETED transfer must have an event, and the event must say the same thing
        int matched = 0;
        Map<Long, BankingTransfer> transfersById = new LinkedHashMap<>();
        for (BankingTransfer t : transfers) {
            transfersById.put(t.id(), t);
            List<ReceivedEvent> forTransfer = eventsByTransfer.get(t.id());
            if (forTransfer == null) {
                findings.add(Finding.forTransfer(DiscrepancyType.MISSING_EVENT, t.id(), t.fromAccount(),
                        "event for transfer " + t.id(), "none received",
                        "COMPLETED transfer " + t.id() + " (" + t.amount().toPlainString() + " " + t.fromAccount()
                                + " -> " + t.toAccount() + ") has no TransferCompleted event"));
                continue;
            }
            Finding mismatch = compare(t, forTransfer);
            if (mismatch == null) {
                matched++;
            } else {
                findings.add(mismatch);
            }
        }

        // 2. Every event must belong to a COMPLETED transfer. Transfers inside the grace window are not in the
        //    list, so ask banking directly before calling it a phantom.
        for (var entry : eventsByTransfer.entrySet()) {
            long transferId = entry.getKey();
            if (transfersById.containsKey(transferId)) {
                continue;
            }
            Optional<TransferLookup> found = lookupTransfer.apply(transferId);
            if (found.isPresent() && "COMPLETED".equals(found.get().status())) {
                continue;   // real but recent: compared on a later run
            }
            ReceivedEvent e = entry.getValue().get(0);
            findings.add(Finding.forTransfer(DiscrepancyType.PHANTOM_EVENT, transferId, e.fromAccount(),
                    "COMPLETED transfer " + transferId + " in banking",
                    found.map(f -> "status " + f.status()).orElse("not found"),
                    "event " + e.eventId() + " refers to transfer " + transferId
                            + " which is not a COMPLETED transfer in banking-service"));
        }

        // 3. Ledger: debits = credits overall, and each account's balance column = sum of its journal lines
        if (ledger.totalDebits().compareTo(ledger.totalCredits()) != 0) {
            findings.add(Finding.forLedger(DiscrepancyType.UNBALANCED_LEDGER,
                    "totalCredits=" + ledger.totalDebits().toPlainString() + " (= totalDebits)",
                    "totalCredits=" + ledger.totalCredits().toPlainString(),
                    "total debits " + ledger.totalDebits().toPlainString() + " != total credits "
                            + ledger.totalCredits().toPlainString()));
        }
        for (LedgerSummary.AccountLedger a : ledger.accounts()) {
            if (a.balance().compareTo(a.ledgerBalance()) != 0) {
                findings.add(Finding.forAccount(DiscrepancyType.BALANCE_DRIFT, a.accountNumber(),
                        a.ledgerBalance().toPlainString(), a.balance().toPlainString(),
                        "balance column " + a.balance().toPlainString() + " != ledger balance "
                                + a.ledgerBalance().toPlainString() + " (sum of journal lines)"));
            }
        }
        return new Result(findings, transfers.size(), events.size(), matched);
    }

    /** null if all events of this transfer agree with it; otherwise one MISMATCH listing the differing fields. */
    private Finding compare(BankingTransfer t, List<ReceivedEvent> events) {
        for (ReceivedEvent e : events) {
            List<String> expected = new ArrayList<>();
            List<String> actual = new ArrayList<>();
            diff("amount", t.amount(), e.amount(), expected, actual);
            diff("fromAccount", t.fromAccount(), e.fromAccount(), expected, actual);
            diff("toAccount", t.toAccount(), e.toAccount(), expected, actual);
            diff("journalEntryId", t.journalEntryId(), e.journalEntryId(), expected, actual);
            if (!expected.isEmpty()) {
                return Finding.forTransfer(DiscrepancyType.MISMATCH, t.id(), t.fromAccount(),
                        String.join(" ", expected), String.join(" ", actual),
                        "event " + e.eventId() + " differs from transfer " + t.id() + " in: "
                                + String.join(", ", expected.stream().map(s -> s.substring(0, s.indexOf('='))).toList()));
            }
        }
        return null;
    }

    private static void diff(String field, Object bankingValue, Object eventValue, List<String> expected, List<String> actual) {
        boolean same = bankingValue instanceof BigDecimal b && eventValue instanceof BigDecimal e
                ? b.compareTo(e) == 0
                : Objects.equals(bankingValue, eventValue);
        if (!same) {
            expected.add(field + "=" + text(bankingValue));
            actual.add(field + "=" + text(eventValue));
        }
    }

    private static String text(Object v) {
        return v instanceof BigDecimal b ? b.toPlainString() : String.valueOf(v);
    }
}
