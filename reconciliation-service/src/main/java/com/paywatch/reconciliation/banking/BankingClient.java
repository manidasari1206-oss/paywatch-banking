package com.paywatch.reconciliation.banking;

import com.paywatch.reconciliation.config.ReconProperties;
import com.paywatch.reconciliation.exception.BankingUnavailableException;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reads from banking-service's INTERNAL reconciliation API. Every failure (connection refused, timeout, 5xx,
 * unreadable body) becomes BankingUnavailableException, which fails the run as a whole.
 */
@Component
public class BankingClient {

    private static final String CORRELATION_HEADER = "X-Correlation-Id";

    private final RestClient http;
    private final int pageSize;

    public BankingClient(RestClient bankingRestClient, ReconProperties props) {
        this.http = bankingRestClient;
        this.pageSize = props.banking().pageSize();
    }

    /** All COMPLETED transfers with completedAt < cutoff, every page. */
    public List<BankingTransfer> completedTransfersBefore(Instant cutoff) {
        List<BankingTransfer> all = new ArrayList<>();
        int page = 0;
        while (true) {
            int p = page;
            TransfersPage result = call(() -> http.get()
                    .uri(u -> u.path("/api/v1/reconciliation/transfers")
                            .queryParam("to", cutoff.toString())
                            .queryParam("page", p)
                            .queryParam("size", pageSize)
                            .build())
                    .header(CORRELATION_HEADER, correlationId())
                    .retrieve()
                    .body(TransfersPage.class), "GET reconciliation/transfers page " + page);
            if (result == null || result.content() == null) {
                throw new BankingUnavailableException("empty answer from reconciliation/transfers", null);
            }
            all.addAll(result.content());
            page++;
            if (page >= result.totalPages() || result.content().isEmpty()) {
                return all;
            }
        }
    }

    public LedgerSummary ledgerSummary() {
        LedgerSummary s = call(() -> http.get().uri("/api/v1/reconciliation/ledger-summary")
                .header(CORRELATION_HEADER, correlationId())
                .retrieve()
                .body(LedgerSummary.class), "GET reconciliation/ledger-summary");
        if (s == null || s.totalDebits() == null || s.totalCredits() == null || s.accounts() == null) {
            throw new BankingUnavailableException("incomplete answer from reconciliation/ledger-summary", null);
        }
        return s;
    }

    /** Empty = banking answered 404 (no such transfer). Any other failure throws. */
    public Optional<TransferLookup> findTransfer(long id) {
        try {
            return Optional.ofNullable(http.get().uri("/api/v1/transfers/{id}", id)
                    .header(CORRELATION_HEADER, correlationId())
                    .retrieve()
                    .body(TransferLookup.class));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            throw new BankingUnavailableException("GET transfers/" + id + " failed: " + e.getMessage(), e);
        }
    }

    private static <T> T call(java.util.function.Supplier<T> request, String what) {
        try {
            return request.get();
        } catch (RestClientException e) {
            throw new BankingUnavailableException(what + " failed: " + e.getMessage(), e);
        }
    }

    private static String correlationId() {
        String id = MDC.get("correlationId");
        return id == null ? "recon" : id;
    }
}
