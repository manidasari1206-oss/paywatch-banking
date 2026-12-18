package com.paywatch.banking.repository;

import com.paywatch.banking.domain.Transfer;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.paywatch.banking.domain.TransferStatus;

import java.util.List;
import java.util.Optional;

public interface TransferRepository extends JpaRepository<Transfer, Long> {

    List<Transfer> findByCorrelationId(String correlationId);

    /** The row that "owns" an Idempotency-Key. FAILED rows never own it, so a failed request can be retried. */
    Optional<Transfer> findFirstByIdempotencyKeyAndStatusNot(String idempotencyKey, TransferStatus status);

    List<Transfer> findByIdempotencyKey(String idempotencyKey);

    // Read-only lists for the web UI. The caller passes a PageRequest already sorted by id desc (newest first).
    Page<Transfer> findByStatus(TransferStatus status, Pageable pageable);

    @Query("select t from Transfer t where t.fromAccount = :account or t.toAccount = :account")
    Page<Transfer> findByAccount(@Param("account") String account, Pageable pageable);

    @Query("select t from Transfer t where (t.fromAccount = :account or t.toAccount = :account) and t.status = :status")
    Page<Transfer> findByAccountAndStatus(@Param("account") String account, @Param("status") TransferStatus status, Pageable pageable);
}
