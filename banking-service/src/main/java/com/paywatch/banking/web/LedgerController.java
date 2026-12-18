package com.paywatch.banking.web;

import com.paywatch.banking.dto.TrialBalanceResponse;
import com.paywatch.banking.service.LedgerService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ledger")
public class LedgerController {

    private final LedgerService ledger;

    public LedgerController(LedgerService ledger) {
        this.ledger = ledger;
    }

    @GetMapping("/trial-balance")
    public TrialBalanceResponse trialBalance() {
        return ledger.trialBalance();
    }
}
