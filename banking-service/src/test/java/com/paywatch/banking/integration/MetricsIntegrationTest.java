package com.paywatch.banking.integration;

import com.paywatch.banking.domain.Account;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The business counters move when transfers happen, and /actuator/prometheus serves them with application=banking-service. */
@AutoConfigureMockMvc
@AutoConfigureObservability   // Spring Boot tests switch metric exporters off by default
class MetricsIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    MeterRegistry registry;

    private double transfers(String result) {
        return registry.get("transfers").tag("result", result).counter().count();
    }

    private double replays() {
        return registry.get("idempotent.replays").counter().count();
    }

    private int submit(String key, Account from, Account to, String amount) throws Exception {
        var request = post("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", adminBearer())
                .content("{\"fromAccount\":\"%s\",\"toAccount\":\"%s\",\"amount\":%s}"
                        .formatted(from.getAccountNumber(), to.getAccountNumber(), amount));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    @Test
    void completedRejectedAndReplayedTransfersAreCounted() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0");
        double completed = transfers("completed"), rejected = transfers("rejected"), replays = replays();
        String key = UUID.randomUUID().toString();

        assertThat(submit(key, a, b, "10.00")).isEqualTo(201);
        assertThat(submit(key, a, b, "10.00")).isEqualTo(201);   // same key: replayed, not executed again
        assertThat(submit(UUID.randomUUID().toString(), a, b, "5000.00")).isEqualTo(422);   // insufficient funds

        assertThat(transfers("completed") - completed).isEqualTo(1);   // the replay did not count as a second transfer
        assertThat(transfers("rejected") - rejected).isEqualTo(1);
        assertThat(replays() - replays).isEqualTo(1);
        assertThat(transfers("failed")).isZero();
    }

    @Test
    void prometheusEndpointExposesTheMetricsWithTheApplicationTag() throws Exception {
        String text = mvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getContentAsString();

        assertThat(text).contains("transfers_total{application=\"banking-service\",result=\"completed\"}");
        assertThat(text).contains("transfers_total{application=\"banking-service\",result=\"rejected\"}");
        assertThat(text).contains("transfers_total{application=\"banking-service\",result=\"failed\"}");
        assertThat(text).contains("idempotent_replays_total{application=\"banking-service\"}");
        assertThat(text).contains("outbox_unpublished_count{application=\"banking-service\"}");
        assertThat(text).contains("hikaricp_connections_active{application=\"banking-service\"");
        assertThat(text).contains("jvm_memory_used_bytes{application=\"banking-service\"");
    }
}
