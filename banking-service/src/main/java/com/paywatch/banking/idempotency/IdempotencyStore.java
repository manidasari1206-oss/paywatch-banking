package com.paywatch.banking.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Redis side of idempotency. Key: idem:transfer:{Idempotency-Key}. Value is either
 * "PROCESSING:{hash}" (30 s) or a StoredResult as JSON (24 h).
 * Redis being down is never fatal: every method catches it, logs a WARN and the DB unique index takes over.
 */
@Component
public class IdempotencyStore {

    public enum Outcome { ACQUIRED, EXISTS, UNAVAILABLE }

    /** Result of trying to claim a key. value is the existing Redis value when outcome = EXISTS. */
    public record Claim(Outcome outcome, String value) {
    }

    static final String PROCESSING_PREFIX = "PROCESSING:";
    static final Duration PROCESSING_TTL = Duration.ofSeconds(30);
    static final Duration RESULT_TTL = Duration.ofSeconds(86_400);

    private static final Logger log = LoggerFactory.getLogger(IdempotencyStore.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    public IdempotencyStore(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    public static String redisKey(String idempotencyKey) {
        return "idem:transfer:" + idempotencyKey;
    }

    /** SET key PROCESSING:{hash} NX EX 30. */
    public Claim claim(String idempotencyKey, String hash) {
        String key = redisKey(idempotencyKey);
        try {
            // Two tries: the existing key can expire between our SET NX and our GET
            for (int attempt = 0; attempt < 2; attempt++) {
                if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, PROCESSING_PREFIX + hash, PROCESSING_TTL))) {
                    return new Claim(Outcome.ACQUIRED, null);
                }
                String existing = redis.opsForValue().get(key);
                if (existing != null) {
                    return new Claim(Outcome.EXISTS, existing);
                }
            }
            return new Claim(Outcome.EXISTS, null);
        } catch (DataAccessException e) {
            unavailable("claim", e);
            return new Claim(Outcome.UNAVAILABLE, null);
        }
    }

    /** Overwrites the key with the final result for 24 h. Returns false if Redis is down. */
    public boolean storeResult(String idempotencyKey, StoredResult result) {
        try {
            redis.opsForValue().set(redisKey(idempotencyKey), objectMapper.writeValueAsString(result), RESULT_TTL);
            return true;
        } catch (DataAccessException e) {
            unavailable("storeResult", e);
            return false;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialise idempotency result", e);
        }
    }

    /** Deletes the key so the client may retry with the same Idempotency-Key. */
    public void release(String idempotencyKey) {
        try {
            redis.delete(redisKey(idempotencyKey));
        } catch (DataAccessException e) {
            // The PROCESSING marker expires by itself after 30 s
            unavailable("release", e);
        }
    }

    /** A null value means the key vanished while we looked: treat it as still in progress. */
    static boolean isProcessing(String value) {
        return value == null || value.startsWith(PROCESSING_PREFIX);
    }

    static String processingHash(String value) {
        return value.substring(PROCESSING_PREFIX.length());
    }

    /** Parses a stored result; null if the value is unreadable (then the DB decides). */
    StoredResult parse(String value) {
        try {
            return objectMapper.readValue(value, StoredResult.class);
        } catch (JsonProcessingException e) {
            log.warn("event=IDEMPOTENCY_VALUE_UNREADABLE error={}", e.getClass().getSimpleName());
            return null;
        }
    }

    private static void unavailable(String operation, DataAccessException e) {
        log.warn("event=IDEMPOTENCY_STORE_UNAVAILABLE operation={} error={} fallback=db_unique_index",
                operation, e.getClass().getSimpleName());
    }
}
