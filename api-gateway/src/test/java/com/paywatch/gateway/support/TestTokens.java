package com.paywatch.gateway.support;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.time.Instant;
import java.util.Date;

/** Makes login tokens like banking-service does (HS256, same claims), signed with the secret the tests give the gateway. */
public final class TestTokens {

    public static final String SECRET = "gateway-test-secret-0123456789-abcdefghijklmnopqrstuv";

    private TestTokens() {
    }

    public static String admin() {
        return token(SECRET, "1", "ADMIN", null, Instant.now(), 1800);
    }

    public static String customer(long customerId) {
        return token(SECRET, "7", "CUSTOMER", customerId, Instant.now(), 1800);
    }

    public static String expired() {
        return token(SECRET, "1", "ADMIN", null, Instant.now().minusSeconds(3600), 1800);
    }

    /** Correct shape, signed with some other secret. */
    public static String signedWithAnotherSecret() {
        return token("another-secret-0123456789-abcdefghijklmnopqrstuvwxyz", "1", "ADMIN", null, Instant.now(), 1800);
    }

    public static String bearer(String token) {
        return "Bearer " + token;
    }

    public static String token(String secret, String sub, String role, Long customerId, Instant issuedAt, long validForSeconds) {
        try {
            JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().subject(sub).claim("role", role)
                    .issueTime(Date.from(issuedAt)).expirationTime(Date.from(issuedAt.plusSeconds(validForSeconds)));
            if (customerId != null) {
                claims.claim("customerId", customerId);
            }
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
            jwt.sign(new MACSigner(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
