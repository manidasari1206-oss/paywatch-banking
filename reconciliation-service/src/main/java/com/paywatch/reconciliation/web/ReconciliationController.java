package com.paywatch.reconciliation.web;

import com.paywatch.reconciliation.domain.Discrepancy;
import com.paywatch.reconciliation.domain.DiscrepancyStatus;
import com.paywatch.reconciliation.domain.ReconRun;
import com.paywatch.reconciliation.domain.RunTrigger;
import com.paywatch.reconciliation.repository.DiscrepancyRepository;
import com.paywatch.reconciliation.repository.ReconRunRepository;
import com.paywatch.reconciliation.service.ReconciliationService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/reconciliation")
public class ReconciliationController {

    private final ReconciliationService reconciliation;
    private final ReconRunRepository runs;
    private final DiscrepancyRepository discrepancies;

    public ReconciliationController(ReconciliationService reconciliation, ReconRunRepository runs,
                                    DiscrepancyRepository discrepancies) {
        this.reconciliation = reconciliation;
        this.runs = runs;
        this.discrepancies = discrepancies;
    }

    @Operation(summary = "Run a reconciliation now and return the finished run (status COMPLETED or FAILED); 409 if one is already running")
    @PostMapping("/run")
    public ReconRun run() {
        return reconciliation.run(RunTrigger.MANUAL);
    }

    @Operation(summary = "Latest runs, newest first")
    @GetMapping("/runs")
    public List<ReconRun> runs(@RequestParam(defaultValue = "20") @Min(1) @Max(200) int limit) {
        return runs.findRecent(limit);
    }
    @Operation(summary = "Discrepancies, newest first; optional status filter (OPEN or RESOLVED)")
    @GetMapping("/discrepancies")
    public List<Discrepancy> discrepancies(@RequestParam(required = false) DiscrepancyStatus status,
                                           @RequestParam(defaultValue = "100") @Min(1) @Max(500) int limit) {
        return discrepancies.find(status, limit);
    }
}
