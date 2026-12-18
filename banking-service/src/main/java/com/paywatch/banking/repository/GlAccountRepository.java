package com.paywatch.banking.repository;

import com.paywatch.banking.domain.GlAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface GlAccountRepository extends JpaRepository<GlAccount, Long> {

    Optional<GlAccount> findByCode(String code);
}
