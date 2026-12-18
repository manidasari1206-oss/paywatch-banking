package com.paywatch.banking.repository;

import com.paywatch.banking.domain.Transfer;
import org.springframework.data.jpa.repository.JpaRepository;

import com.paywatch.banking.domain.TransferStatus;

import java.util.List;
import java.util.Optional;

public interface TransferRepository extends JpaRepository<Transfer, Long> {

    List<Transfer> findByCorrelationId(String correlationId);

    /** The row that "owns" an Idempotency-Key. FAILED rows never own it, so a failed request can be retried. */
    Optional<Transfer> findFirstByIdempotencyKeyAndStatusNot(String idempotencyKey, TransferStatus status);

    List<Transfer> findByIdempotencyKey(String idempotencyKey);
}
