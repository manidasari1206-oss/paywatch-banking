package com.paywatch.reconciliation.domain;

import java.time.Instant;

public record Discrepancy(long id, DiscrepancyType type, String discrepancyKey, Long transferId, String account,
                          String expected, String actual, String details, DiscrepancyStatus status,
                          long firstSeenRunId, Instant lastSeenAt, Instant resolvedAt) {
}
