package com.paywatch.banking.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Business counters for transfers. Tags are low-cardinality on purpose (a fixed set of results);
 * never put account numbers or ids in a tag. All series are created at startup so they show 0 before the first event.
 */
@Component
public class TransferMetrics {

    private final Counter completed;
    private final Counter rejected;
    private final Counter failed;
    private final Counter replays;

    public TransferMetrics(MeterRegistry registry) {
        this.completed = transfers(registry, "completed");
        this.rejected = transfers(registry, "rejected");
        this.failed = transfers(registry, "failed");
        this.replays = Counter.builder("idempotent.replays")
                .description("POST /transfers answered from a stored result instead of running the transfer again")
                .register(registry);
    }

    private static Counter transfers(MeterRegistry registry, String result) {
        return Counter.builder("transfers").tag("result", result)
                .description("Transfer attempts by outcome").register(registry);
    }

    public void completed() {
        completed.increment();
    }

    public void rejected() {
        rejected.increment();
    }

    public void failed() {
        failed.increment();
    }

    public void replay() {
        replays.increment();
    }
}
