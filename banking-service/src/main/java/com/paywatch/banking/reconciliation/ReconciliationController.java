package com.paywatch.banking.reconciliation;

import com.paywatch.banking.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * INTERNAL API for reconciliation-service. Read-only; not meant to be exposed to customers through the gateway.
 */
@Tag(name = "internal-reconciliation", description = "INTERNAL: read-only data for reconciliation-service")
@RestController
@RequestMapping("/api/v1/reconciliation")
public class ReconciliationController {

    private final ReconciliationReadService reads;

    public ReconciliationController(ReconciliationReadService reads) {
        this.reads = reads;
    }

    @Operation(summary = "INTERNAL: COMPLETED transfers with from <= completedAt < to, ordered by id")
    @GetMapping("/transfers")
    public PageResponse<ReconTransferDto> transfers(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "500") @Min(1) @Max(1000) int size) {
        return reads.completedTransfers(from, to, page, size);
    }

    @Operation(summary = "INTERNAL: ledger totals, and per account the balance column vs the sum of its journal lines")
    @GetMapping("/ledger-summary")
    public LedgerSummaryResponse ledgerSummary() {
        return reads.ledgerSummary();
    }
}
