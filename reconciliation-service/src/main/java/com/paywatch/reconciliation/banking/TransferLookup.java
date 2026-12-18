package com.paywatch.reconciliation.banking;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** The two fields we need from banking-service GET /api/v1/transfers/{id}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TransferLookup(long id, String status) {
}
