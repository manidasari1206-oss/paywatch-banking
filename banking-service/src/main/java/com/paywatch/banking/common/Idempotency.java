package com.paywatch.banking.common;

import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.RejectReason;

import java.util.regex.Pattern;

public final class Idempotency {

    public static final String HEADER = "Idempotency-Key";
    public static final String REPLAY_HEADER = "Idempotent-Replay";
    public static final String MDC_KEY = "idempotencyKey";
    public static final int MAX_LENGTH = 64;

    // Printable ASCII, no spaces: keeps the key safe to put in logs and Redis key names
    private static final Pattern ALLOWED = Pattern.compile("[!-~]+");

    private Idempotency() {
    }

    public static void requireValidKey(String key) {
        if (key == null || key.isBlank()) {
            throw new BusinessRejectionException(RejectReason.INVALID_IDEMPOTENCY_KEY, "Idempotency-Key header is required");
        }
        if (key.length() > MAX_LENGTH) {
            throw new BusinessRejectionException(RejectReason.INVALID_IDEMPOTENCY_KEY,
                    "Idempotency-Key must be at most " + MAX_LENGTH + " characters");
        }
        if (!ALLOWED.matcher(key).matches()) {
            throw new BusinessRejectionException(RejectReason.INVALID_IDEMPOTENCY_KEY,
                    "Idempotency-Key may only contain printable ASCII characters without spaces");
        }
    }
}
