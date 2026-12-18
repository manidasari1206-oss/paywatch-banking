package com.paywatch.banking.repository;

import com.paywatch.banking.domain.JournalEntry;
import org.springframework.data.jpa.repository.JpaRepository;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, Long> {

    long countByCorrelationId(String correlationId);
}
