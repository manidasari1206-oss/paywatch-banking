package com.paywatch.gateway.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Instant;

/**
 * Checks the JWT that banking-service issued (HS256, the same shared secret). The gateway only verifies; it never issues.
 * banking-service checks the same token again, so a request that bypasses the gateway is still not trusted.
 */
@Component
public class TokenVerifier {

    private static final Logger log = LoggerFactory.getLogger(TokenVerifier.class);
    private static final int MIN_SECRET_BYTES = 32;
    /** Local development only; banking-service has the same default so host-run services work without setup. */
    static final String DEV_SECRET = "paywatch-dev-only-jwt-secret-do-not-use-in-docker";

    /** The caller, from the claims. customerId is null for the admin. */
    public record Caller(String userId, String role, Long customerId) {
        public boolean isAdmin() {
            return "ADMIN".equals(role);
        }
    }

    /** reason is for the log only: missing, expired, bad_signature, ... */
    public static class InvalidTokenException extends RuntimeException {
        private final String reason;

        public InvalidTokenException(String reason) {
            super(reason);
            this.reason = reason;
        }

        public String reason() { return reason; }
    }

    private final MACVerifier verifier;

    public TokenVerifier(@Value("${paywatch.jwt.secret:}") String configuredSecret, Environment env) {
        String value = configuredSecret == null ? "" : configuredSecret.trim();
        if (value.isEmpty()) {
            if (env.acceptsProfiles(Profiles.of("docker"))) {
                throw new IllegalStateException("PAYWATCH_JWT_SECRET is not set (needed in the docker profile)");
            }
            log.warn("event=JWT_DEV_SECRET_IN_USE message=PAYWATCH_JWT_SECRET is not set, using the built-in development secret");
            value = DEV_SECRET;
        }
        byte[] secret = value.getBytes(StandardCharsets.UTF_8);
        if (secret.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("PAYWATCH_JWT_SECRET must be at least " + MIN_SECRET_BYTES + " bytes long");
        }
        try {
            this.verifier = new MACVerifier(secret);
        } catch (JOSEException e) {
            throw new IllegalStateException("Invalid JWT secret", e);
        }
    }

    public Caller verify(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
                throw new InvalidTokenException("wrong_algorithm");
            }
            if (!jwt.verify(verifier)) {
                throw new InvalidTokenException("bad_signature");
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (claims.getExpirationTime() == null) {
                throw new InvalidTokenException("no_expiry");
            }
            if (!claims.getExpirationTime().toInstant().isAfter(Instant.now())) {
                throw new InvalidTokenException("expired");
            }
            String role = claims.getStringClaim("role");
            if (!"ADMIN".equals(role) && !"CUSTOMER".equals(role)) {
                throw new InvalidTokenException("bad_role");
            }
            if (claims.getSubject() == null) {
                throw new InvalidTokenException("no_subject");
            }
            return new Caller(claims.getSubject(), role, claims.getLongClaim("customerId"));
        } catch (ParseException | JOSEException e) {
            throw new InvalidTokenException("malformed");
        }
    }
}
