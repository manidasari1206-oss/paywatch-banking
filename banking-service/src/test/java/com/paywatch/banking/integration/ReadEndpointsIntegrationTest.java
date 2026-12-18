package com.paywatch.banking.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.banking.domain.Account;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.service.TransferService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** The read-only list endpoints added for the web UI. */
@AutoConfigureMockMvc
class ReadEndpointsIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    TransferService transfers;

    @Test
    void customersAreListedPagedByIdAndCustomerAccountsAreReturned() throws Exception {
        Account a = newAccount("10.00");
        Account b = newAccount("0");

        JsonNode page = getJson("/api/v1/customers?size=2&page=0");
        assertThat(page.get("size").asInt()).isEqualTo(2);
        assertThat(page.get("content").size()).isLessThanOrEqualTo(2);
        assertThat(page.get("totalElements").asLong()).isGreaterThanOrEqualTo(2);
        long first = page.get("content").get(0).get("id").asLong();
        assertThat(page.get("content").get(0).has("fullName")).isTrue();

        JsonNode accounts = getJson("/api/v1/customers/" + a.getCustomerId() + "/accounts");
        assertThat(accounts.size()).isEqualTo(1);
        assertThat(accounts.get(0).get("accountNumber").asText()).isEqualTo(a.getAccountNumber());
        assertThat(accounts.get(0).get("currency").asText()).isEqualTo("USD");
        assertThat(new BigDecimal(accounts.get(0).get("balance").asText())).isEqualByComparingTo("10.00");
        assertThat(first).isPositive();
        assertThat(b.getCustomerId()).isNotEqualTo(a.getCustomerId());

        assertThat(status("/api/v1/customers/9999999/accounts")).isEqualTo(404);
    }

    @Test
    void transfersAreListedNewestFirstWithAccountAndStatusFilters() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0");
        var first = transfers.transfer(new TransferRequest(a.getAccountNumber(), b.getAccountNumber(), new BigDecimal("10.00"), "one"));
        var second = transfers.transfer(new TransferRequest(a.getAccountNumber(), b.getAccountNumber(), new BigDecimal("20.00"), "two"));
        try {
            transfers.transfer(new TransferRequest(a.getAccountNumber(), b.getAccountNumber(), new BigDecimal("5000.00"), "too much"));
        } catch (RuntimeException expected) {
            // saved as REJECTED
        }

        // account filter matches money going out AND coming in, newest first, rejected ones included
        JsonNode all = getJson("/api/v1/transfers?account=" + b.getAccountNumber());
        assertThat(all.get("content").size()).isEqualTo(3);
        assertThat(all.get("content").get(0).get("status").asText()).isEqualTo("REJECTED");
        assertThat(all.get("content").get(1).get("id").asLong()).isEqualTo(second.getId());
        assertThat(all.get("content").get(2).get("id").asLong()).isEqualTo(first.getId());

        JsonNode completed = getJson("/api/v1/transfers?account=" + a.getAccountNumber() + "&status=COMPLETED");
        assertThat(completed.get("content").size()).isEqualTo(2);
        assertThat(completed.get("totalElements").asLong()).isEqualTo(2);

        JsonNode paged = getJson("/api/v1/transfers?account=" + a.getAccountNumber() + "&status=COMPLETED&size=1&page=1");
        assertThat(paged.get("content").size()).isEqualTo(1);
        assertThat(paged.get("content").get(0).get("id").asLong()).isEqualTo(first.getId());
        assertThat(paged.get("totalPages").asInt()).isEqualTo(2);

        // no filter at all works and is capped at 100
        assertThat(getJson("/api/v1/transfers?size=1000").get("size").asInt()).isEqualTo(100);
        assertThat(status("/api/v1/transfers?status=NOPE")).isEqualTo(400);
        assertThat(status("/api/v1/transfers?account=bad%20number!")).isEqualTo(400);
    }

    private int status(String url) throws Exception {
        return mvc.perform(get(url).header("Authorization", adminBearer())).andReturn().getResponse().getStatus();
    }

    private JsonNode getJson(String url) throws Exception {
        var res = mvc.perform(get(url).header("Authorization", adminBearer())).andReturn().getResponse();
        assertThat(res.getStatus()).as(url).isEqualTo(200);
        return json.readTree(res.getContentAsString());
    }
}
