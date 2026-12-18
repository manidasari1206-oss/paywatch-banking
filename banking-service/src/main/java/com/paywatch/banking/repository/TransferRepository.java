package com.paywatch.banking.repository;

import com.paywatch.banking.domain.Transfer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TransferRepository extends JpaRepository<Transfer, Long> {

    List<Transfer> findByCorrelationId(String correlationId);
}
