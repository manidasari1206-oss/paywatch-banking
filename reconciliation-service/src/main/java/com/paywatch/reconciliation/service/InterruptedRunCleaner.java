package com.paywatch.reconciliation.service;

import com.paywatch.reconciliation.repository.ReconRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Clock;

/** A run left RUNNING by a crash would block every later run (one RUNNING row at most): close it at startup. */
@Component
public class InterruptedRunCleaner {

    private static final Logger log = LoggerFactory.getLogger(InterruptedRunCleaner.class);

    private final ReconRunRepository runs;
    private final Clock clock;

    public InterruptedRunCleaner(ReconRunRepository runs, Clock clock) {
        this.runs = runs;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedRuns() {
        int n = runs.failInterrupted(clock.instant());
        if (n > 0) {
            log.warn("event=RECON_RUN_FAILED runs={} error=\"interrupted: service stopped during the run\"", n);
        }
    }
}
