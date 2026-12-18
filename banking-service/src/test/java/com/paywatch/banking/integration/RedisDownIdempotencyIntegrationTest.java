package com.paywatch.banking.integration;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.repository.TransferRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Redis points at a port where nothing listens: transfers must still work and duplicates must still replay. */
@AutoConfigureMockMvc
class RedisDownIdempotencyIntegrationTest extends AbstractIntegrationTest {

    /** Replaces the auto-configured connection factory (which would use the Testcontainers Redis). */
    @TestConfiguration(proxyBeanMethods = false)
    static class DeadRedis {
        @Bean
        LettuceConnectionFactory redisConnectionFactory() {
            return new LettuceConnectionFactory(new RedisStandaloneConfiguration("localhost", 1),
                    LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(500)).build());
        }
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    TransferRepository transfers;
    @Autowired
    StringRedisTemplate redis;

    private MvcResult postTransfer(String key, Account from, Account to) throws Exception {
        return mvc.perform(post("/api/v1/transfers")
                .header("Authorization", adminBearer())
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccount\":\"%s\",\"toAccount\":\"%s\",\"amount\":15.00}"
                        .formatted(from.getAccountNumber(), to.getAccountNumber()))).andReturn();
    }

    @Test
    void redisReallyIsDown() {
        assertThatThrownBy(() -> redis.hasKey("anything")).isInstanceOf(DataAccessException.class);
    }

    @Test
    void withoutRedisTheDatabaseAloneKeepsTransfersIdempotent() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        String key = "redis-down-" + UUID.randomUUID();

        MvcResult first = postTransfer(key, a, b);
        MvcResult second = postTransfer(key, a, b);

        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(second.getResponse().getStatus()).isEqualTo(201);
        assertThat(second.getResponse().getHeader("Idempotent-Replay")).isEqualTo("true");
        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        assertThat(balanceOf(a)).isEqualByComparingTo("85.00");
        assertThat(transfers.findByIdempotencyKey(key)).hasSize(1);
    }

    /** Parallel duplicates all pass the DB pre-check; the unique index must stop all but one, and nobody gets a 500. */
    @Test
    void parallelDuplicatesWithoutRedisAreStoppedByTheUniqueIndex() throws Exception {
        Account a = newAccount("100.00");
        Account b = newAccount("0.00");
        String key = "redis-down-parallel-" + UUID.randomUUID();

        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                return postTransfer(key, a, b);
            }));
        }
        go.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<MvcResult> f : futures) {
            statuses.add(f.get(60, TimeUnit.SECONDS).getResponse().getStatus());
        }
        pool.shutdown();

        assertThat(statuses).containsOnly(201);
        assertThat(transfers.findByIdempotencyKey(key)).hasSize(1);
        assertThat(balanceOf(a)).isEqualByComparingTo("85.00");
    }
}
