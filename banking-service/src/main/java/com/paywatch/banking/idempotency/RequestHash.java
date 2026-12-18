package com.paywatch.banking.idempotency;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** SHA-256 (hex, 64 chars) of "from|to|amount", so "500", "500.0" and "500.00" hash the same. */
public final class RequestHash {

    private RequestHash() {
    }

    public static String of(String from, String to, BigDecimal amount) {
        return sha256(from + "|" + to + "|" + normalise(amount));
    }

    static String normalise(BigDecimal amount) {
        BigDecimal stripped = amount.stripTrailingZeros();
        // More than 2 decimals is invalid anyway: keep it exact so it never collides with a valid amount
        return (stripped.scale() <= 2 ? stripped.setScale(2) : stripped).toPlainString();
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
