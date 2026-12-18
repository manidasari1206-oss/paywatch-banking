package com.paywatch.banking.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.paywatch.banking.domain.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Instant;
import java.util.Date;

/**
 * Creates and checks the login tokens: JWT, HS256 (one shared secret), 30 minutes by default.
 * Claims: sub = user id, role, customerId (absent for the admin), iat, exp.
 */
@Component
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    private static final int MIN_SECRET_BYTES = 32;   // HS256 needs a 256-bit key
    /** Local development only. The gateway has the same default, so host-run services work without any setup. */
    static final String DEV_SECRET = "paywatch-dev-only-jwt-secret-do-not-use-in-docker";

    private final byte[] secret;
    private final long ttlSeconds;
    private final MACVerifier verifier;

    public JwtService(@Value("${paywatch.jwt.secret:}") String configuredSecret,
                      @Value("${paywatch.jwt.ttl-seconds:1800}") long ttlSeconds, Environment env) {
        String value = configuredSecret == null ? "" : configuredSecret.trim();
        if (value.isEmpty()) {
            if (env.acceptsProfiles(Profiles.of("docker"))) {
                throw new IllegalStateException("PAYWATCH_JWT_SECRET is not set (needed in the docker profile)");
            }
            log.warn("event=JWT_DEV_SECRET_IN_USE message=PAYWATCH_JWT_SECRET is not set, using the built-in development secret");
            value = DEV_SECRET;
        }
        this.secret = value.getBytes(StandardCharsets.UTF_8);
        if (secret.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("PAYWATCH_JWT_SECRET must be at least " + MIN_SECRET_BYTES + " bytes long");
        }
        this.ttlSeconds = ttlSeconds;
        try {
            this.verifier = new MACVerifier(secret);
        } catch (JOSEException e) {
            throw new IllegalStateException("Invalid JWT secret", e);
        }
    }

    public long ttlSeconds() {
        return ttlSeconds;
    }

    public String issue(AuthUser user) {
        return issue(user, Instant.now(), ttlSeconds);
    }

    /** Also used by tests, to make expired tokens. */
    public String issue(AuthUser user, Instant issuedAt, long validForSeconds) {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .subject(String.valueOf(user.userId()))
                .claim("role", user.role().name())
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(issuedAt.plusSeconds(validForSeconds)));
        if (user.customerId() != null) {
            claims.claim("customerId", user.customerId());
        }
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
            jwt.sign(new MACSigner(secret));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign the token", e);
        }
    }

    public AuthUser verify(String token) {
        return verify(token, Instant.now());
    }

    AuthUser verify(String token, Instant now) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            // Only HS256: a token that claims another algorithm (or "none") is refused before the signature is looked at
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
                throw new InvalidTokenException("wrong_algorithm");
            }
            if (!jwt.verify(verifier)) {
                throw new InvalidTokenException("bad_signature");
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date exp = claims.getExpirationTime();
            if (exp == null) {
                throw new InvalidTokenException("no_expiry");
            }
            if (!exp.toInstant().isAfter(now)) {
                throw new InvalidTokenException("expired");
            }
            Role role = Role.valueOf(claims.getStringClaim("role"));
            Long customerId = claims.getLongClaim("customerId");
            if (role == Role.CUSTOMER && customerId == null) {
                throw new InvalidTokenException("no_customer");
            }
            return new AuthUser(Long.valueOf(claims.getSubject()), role, customerId);
        } catch (ParseException | JOSEException | IllegalArgumentException | NullPointerException e) {
            throw new InvalidTokenException("malformed");
        }
    }
}
