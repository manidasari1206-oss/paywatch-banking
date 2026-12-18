package com.paywatch.reconciliation.service;

import com.paywatch.reconciliation.banking.BankingClient;
import com.paywatch.reconciliation.banking.BankingTransfer;
import com.paywatch.reconciliation.banking.LedgerSummary;
import com.paywatch.reconciliation.config.ReconProperties;
import com.paywatch.reconciliation.domain.Discrepancy;
import com.paywatch.reconciliation.domain.ReceivedEvent;
import com.paywatch.reconciliation.domain.ReconRun;
import com.paywatch.reconciliation.domain.RunTrigger;
import com.paywatch.reconciliation.exception.RunAlreadyInProgressException;
import com.paywatch.reconciliation.metrics.ReconMetrics;
import com.paywatch.reconciliation.repository.ReceivedEventRepository;
import com.paywatch.reconciliation.repository.ReconRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * One reconciliation run: start (only one at a time), fetch banking data, load our events, compare,
 * then store the outcome in one transaction. Any failure before that last step marks the run FAILED and
 * leaves all discrepancies untouched.
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private final ReconRunRepository runs;
    private final ReceivedEventRepository events;
    private final BankingClient banking;
    private final ReconciliationChecker checker;
    private final DiscrepancyWriter writer;
    private final ReconProperties props;
    private final Clock clock;
    private final ReconMetrics metrics;

    public ReconciliationService(ReconRunRepository runs, ReceivedEventRepository events, BankingClient banking,
                                 ReconciliationChecker checker, DiscrepancyWriter writer, ReconProperties props, Clock clock,
                                 ReconMetrics metrics) {
        this.runs = runs;
        this.events = events;
        this.banking = banking;
        this.checker = checker;
        this.writer = writer;
        this.props = props;
        this.clock = clock;
        this.metrics = metrics;
    }

    /** @throws com.paywatch.reconciliation.exception.RunAlreadyInProgressException if another run is RUNNING */
    public ReconRun run(RunTrigger trigger) {
        long runId;
        try {
            runId = runs.start(trigger, clock.instant());
        } catch (RunAlreadyInProgressException e) {
            metrics.runSkipped();
            throw e;
        }
        String previousCorrelation = MDC.get("correlationId");
        MDC.put("runId", String.valueOf(runId));
        if (previousCorrelation == null) {
            MDC.put("correlationId", "recon-run-" + runId);   // sent to banking-service as X-Correlation-Id
        }
        long start = System.nanoTime();
        try {
            Instant cutoff = clock.instant().minusSeconds(props.graceSeconds());
            log.info("event=RECON_RUN_STARTED runId={} trigger={} cutoff={} graceSeconds={} minTransferId={}",
                    runId, trigger, cutoff, props.graceSeconds(), props.minTransferId());

            List<BankingTransfer> transfers = banking.completedTransfersBefore(cutoff).stream()
                    .filter(t -> t.id() >= props.minTransferId()).toList();
            LedgerSummary ledger = banking.ledgerSummary();
            List<ReceivedEvent> received = events.findFromTransferId(props.minTransferId());   // after the transfers: nothing listed is missed

            ReconciliationChecker.Result result = checker.check(transfers, received, ledger, banking::findTransfer);
            log.info("event=RECON_MATCHED runId={} matched={} transfersChecked={} eventsChecked={}",
                    runId, result.matched(), result.transfersChecked(), result.eventsChecked());

            DiscrepancyWriter.Outcome outcome = writer.apply(runId, result, clock.instant());   // committed here

            for (Discrepancy d : outcome.opened()) {
                log.warn("event=RECON_DISCREPANCY_FOUND runId={} discrepancyId={} type={} transferId={} account={} expected=\"{}\" actual=\"{}\"",
                        runId, d.id(), d.type(), d.transferId(), d.account(), d.expected(), d.actual());
            }
            for (Discrepancy d : outcome.resolved()) {
                log.info("event=RECON_DISCREPANCY_RESOLVED runId={} discrepancyId={} type={} transferId={} account={} firstSeenRunId={}",
                        runId, d.id(), d.type(), d.transferId(), d.account(), d.firstSeenRunId());
            }
            log.info("event=RECON_RUN_COMPLETED runId={} status=COMPLETED transfersChecked={} eventsChecked={} matched={} "
                            + "discrepancies={} new={} stillOpen={} resolved={} durationMs={}",
                    runId, result.transfersChecked(), result.eventsChecked(), result.matched(),
                    outcome.opened().size() + outcome.stillOpen(), outcome.opened().size(), outcome.stillOpen(),
                    outcome.resolved().size(), (System.nanoTime() - start) / 1_000_000);
            metrics.runCompleted();
        } catch (RuntimeException e) {
            String error = describe(e);
            runs.fail(runId, clock.instant(), error);
            metrics.runFailed();
            log.error("event=RECON_RUN_FAILED runId={} durationMs={} error=\"{}\"",
                    runId, (System.nanoTime() - start) / 1_000_000, error);
        } finally {
            MDC.remove("runId");
            if (previousCorrelation == null) {
                MDC.remove("correlationId");
            }
        }
        return runs.findById(runId).orElseThrow();
    }

    private static String describe(Throwable e) {
        String text = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        return text.length() > 500 ? text.substring(0, 500) : text;
    }
}
