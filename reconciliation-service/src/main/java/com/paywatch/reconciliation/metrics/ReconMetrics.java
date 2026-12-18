package com.paywatch.reconciliation.metrics;

import com.paywatch.reconciliation.domain.DiscrepancyType;
import com.paywatch.reconciliation.repository.DiscrepancyRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Reconciliation metrics. Tags are fixed sets (run status, discrepancy type): never ids or account numbers.
 * The open-discrepancy gauges ask the database on every scrape, so they always match the discrepancies table.
 */
@Component
public class ReconMetrics {

    private final Counter completed;
    private final Counter failed;
    private final Counter skipped;

    public ReconMetrics(MeterRegistry registry, DiscrepancyRepository discrepancies) {
        this.completed = runs(registry, "COMPLETED");
        this.failed = runs(registry, "FAILED");
        this.skipped = runs(registry, "SKIPPED");
        for (DiscrepancyType type : DiscrepancyType.values()) {
            Gauge.builder("recon.discrepancies.open", discrepancies, repo -> {
                        try {
                            return repo.countOpen(type);
                        } catch (RuntimeException e) {
                            return Double.NaN;   // database down: report "unknown" rather than fail the scrape
                        }
                    })
                    .tag("type", type.name())
                    .description("Discrepancies currently OPEN, by type")
                    .register(registry);
        }
    }

    private static Counter runs(MeterRegistry registry, String status) {
        return Counter.builder("recon.runs").tag("status", status)
                .description("Reconciliation runs by outcome (SKIPPED = another run was already in progress)")
                .register(registry);
    }

    public void runCompleted() {
        completed.increment();
    }

    public void runFailed() {
        failed.increment();
    }

    public void runSkipped() {
        skipped.increment();
    }
}
