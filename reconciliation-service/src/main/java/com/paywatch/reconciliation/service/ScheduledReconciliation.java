package com.paywatch.reconciliation.service;

import com.paywatch.reconciliation.domain.RunTrigger;
import com.paywatch.reconciliation.exception.RunAlreadyInProgressException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Runs a reconciliation every recon.schedule.interval-ms. Off with recon.schedule.enabled=false. */
@Component
@ConditionalOnProperty(prefix = "recon.schedule", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ScheduledReconciliation {

    private static final Logger log = LoggerFactory.getLogger(ScheduledReconciliation.class);

    private final ReconciliationService reconciliation;

    public ScheduledReconciliation(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(fixedDelayString = "${recon.schedule.interval-ms:60000}", initialDelayString = "${recon.schedule.interval-ms:60000}")
    public void runScheduled() {
        try {
            reconciliation.run(RunTrigger.SCHEDULED);
        } catch (RunAlreadyInProgressException e) {
            log.info("event=RECON_RUN_SKIPPED reason=\"a run is already in progress\"");
        } catch (RuntimeException e) {
            // never let the scheduler thread die; the run itself was already marked FAILED where possible
            log.error("event=RECON_RUN_FAILED error=\"{}\"", e.toString());
        }
    }
}
