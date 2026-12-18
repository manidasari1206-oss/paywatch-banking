package com.paywatch.banking.web;

import com.paywatch.banking.dto.TrialBalanceResponse;
import com.paywatch.banking.security.AccessPolicy;
import com.paywatch.banking.service.LedgerService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ledger")
public class LedgerController {

    private final LedgerService ledger;
    private final AccessPolicy access;

    public LedgerController(LedgerService ledger, AccessPolicy access) {
        this.ledger = ledger;
        this.access = access;
    }

    @GetMapping("/trial-balance")
    public TrialBalanceResponse trialBalance() {
        access.requireAdmin();
        return ledger.trialBalance();
    }
}
