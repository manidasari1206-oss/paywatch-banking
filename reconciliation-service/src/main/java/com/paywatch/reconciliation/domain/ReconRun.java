package com.paywatch.reconciliation.domain;

import java.time.Instant;

public record ReconRun(long id, RunTrigger trigger, Instant startedAt, Instant finishedAt, RunStatus status,
                       Integer transfersChecked, Integer eventsChecked, Integer matched, Integer discrepanciesFound,
                       String error) {
}
