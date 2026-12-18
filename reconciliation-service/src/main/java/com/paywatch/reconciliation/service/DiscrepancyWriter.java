package com.paywatch.reconciliation.service;

import com.paywatch.reconciliation.domain.Discrepancy;
import com.paywatch.reconciliation.domain.Finding;
import com.paywatch.reconciliation.repository.DiscrepancyRepository;
import com.paywatch.reconciliation.repository.ReconRunRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Applies the findings of one COMPLETE run in ONE transaction: open new discrepancies, refresh the ones still
 * there, resolve the ones that are gone, and mark the run COMPLETED. Only called with full data, never after a
 * banking error, so partial data can never open or resolve anything.
 */
@Service
public class DiscrepancyWriter {

    public record Outcome(List<Discrepancy> opened, int stillOpen, List<Discrepancy> resolved) {
    }

    private final DiscrepancyRepository discrepancies;
    private final ReconRunRepository runs;

    public DiscrepancyWriter(DiscrepancyRepository discrepancies, ReconRunRepository runs) {
        this.discrepancies = discrepancies;
        this.runs = runs;
    }

    @Transactional
    public Outcome apply(long runId, ReconciliationChecker.Result result, Instant now) {
        Map<String, Discrepancy> open = discrepancies.findOpen().stream()
                .collect(Collectors.toMap(Discrepancy::discrepancyKey, Function.identity()));
        List<Discrepancy> opened = new ArrayList<>();
        int stillOpen = 0;
        Set<String> seen = new HashSet<>();
        for (Finding f : result.findings()) {
            if (!seen.add(f.key())) {
                continue;
            }
            Discrepancy existing = open.get(f.key());
            if (existing != null) {
                discrepancies.touch(existing.id(), f, now);
                stillOpen++;
            } else {
                opened.add(discrepancies.insert(f, runId, now));
            }
        }
        List<Discrepancy> resolved = new ArrayList<>();
        for (Discrepancy d : open.values()) {
            if (!seen.contains(d.discrepancyKey())) {
                discrepancies.resolve(d.id(), now);
                resolved.add(d);
            }
        }
        runs.complete(runId, now, result.transfersChecked(), result.eventsChecked(), result.matched(), seen.size());
        return new Outcome(opened, stillOpen, resolved);
    }
}
