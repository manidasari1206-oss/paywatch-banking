package com.paywatch.reconciliation.banking;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TransfersPage(List<BankingTransfer> content, int page, int size, long totalElements, int totalPages) {
}
