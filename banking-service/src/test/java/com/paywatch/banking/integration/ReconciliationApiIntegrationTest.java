package com.paywatch.banking.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.banking.domain.Account;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.service.TransferService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@AutoConfigureMockMvc
class ReconciliationApiIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    TransferService transfers;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void transfersEndpointListsOnlyCompletedTransfersInTheWindow() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0");
        Instant before = Instant.now();
        var ok = transfers.transfer(new TransferRequest(a.getAccountNumber(), b.getAccountNumber(), new BigDecimal("25.00"), "recon"));
        try {   // rejected: insufficient funds, must not be listed
            transfers.transfer(new TransferRequest(a.getAccountNumber(), b.getAccountNumber(), new BigDecimal("1000.00"), "too much"));
        } catch (RuntimeException expected) {
            // REJECTED row is saved anyway
        }
        Instant after = Instant.now().plusMillis(1);

        JsonNode page = getJson("/api/v1/reconciliation/transfers?from=" + before + "&to=" + after + "&size=500");
        JsonNode mine = null;
        for (JsonNode t : page.get("content")) {
            if (a.getAccountNumber().equals(t.get("fromAccount").asText())) {
                assertThat(mine).as("only one completed transfer from this account").isNull();
                mine = t;
            }
        }
        assertThat(mine).isNotNull();
        assertThat(mine.get("id").asLong()).isEqualTo(ok.getId());
        assertThat(mine.get("toAccount").asText()).isEqualTo(b.getAccountNumber());
        assertThat(new BigDecimal(mine.get("amount").asText())).isEqualByComparingTo("25.00");
        assertThat(mine.get("journalEntryId").asLong()).isEqualTo(ok.getJournalEntryId());
        assertThat(mine.get("completedAt").asText()).isNotBlank();

        // a window in the past does not contain it
        JsonNode old = getJson("/api/v1/reconciliation/transfers?to=" + before);
        for (JsonNode t : old.get("content")) {
            assertThat(t.get("id").asLong()).isNotEqualTo(ok.getId());
        }
        assertThat(mvc.perform(get("/api/v1/reconciliation/transfers?size=5000")).andReturn().getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void ledgerSummaryIsBalancedAndShowsBalanceDriftPerAccount() throws Exception {
        Account a = newAccount("80.00");
        Account b = newAccount("0");
        transfers.transfer(new TransferRequest(a.getAccountNumber(), b.getAccountNumber(), new BigDecimal("30.00"), "recon"));

        JsonNode summary = getJson("/api/v1/reconciliation/ledger-summary");
        assertThat(summary.get("balanced").asBoolean()).isTrue();
        assertThat(new BigDecimal(summary.get("totalDebits").asText()))
                .isEqualByComparingTo(new BigDecimal(summary.get("totalCredits").asText()));
        JsonNode n = account(summary, a.getAccountNumber());
        assertThat(new BigDecimal(n.get("balance").asText())).isEqualByComparingTo("50.00");
        assertThat(new BigDecimal(n.get("ledgerBalance").asText())).isEqualByComparingTo("50.00");

        // someone edits the balance column directly: the ledger still says 30.00
        jdbc.update("UPDATE accounts SET balance = 99.00 WHERE account_number = ?", b.getAccountNumber());
        JsonNode drifted = account(getJson("/api/v1/reconciliation/ledger-summary"), b.getAccountNumber());
        assertThat(new BigDecimal(drifted.get("balance").asText())).isEqualByComparingTo("99.00");
        assertThat(new BigDecimal(drifted.get("ledgerBalance").asText())).isEqualByComparingTo("30.00");
    }

    private JsonNode account(JsonNode summary, String number) {
        for (JsonNode n : summary.get("accounts")) {
            if (number.equals(n.get("accountNumber").asText())) {
                return n;
            }
        }
        throw new AssertionError("account " + number + " not in summary");
    }

    private JsonNode getJson(String url) throws Exception {
        var res = mvc.perform(get(url)).andReturn().getResponse();
        assertThat(res.getStatus()).as(url).isEqualTo(200);
        return json.readTree(res.getContentAsString());
    }
}
