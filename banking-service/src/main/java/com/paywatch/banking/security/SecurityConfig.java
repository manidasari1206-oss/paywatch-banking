package com.paywatch.banking.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class SecurityConfig {

    /** BCrypt only (spring-security-crypto). Strength 10 = about 60 ms per hash, slow enough to hurt password guessing. */
    @Bean
    public PasswordEncoder passwordEncoder(@Value("${paywatch.security.bcrypt-strength:10}") int strength) {
        return new BCryptPasswordEncoder(strength);
    }
}
