package com.paywatch.banking.repository;

import com.paywatch.banking.domain.JournalLine;
import com.paywatch.banking.dto.StatementLineDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JournalLineRepository extends JpaRepository<JournalLine, Long> {

    long countByAccountId(Long accountId);

    @Query(value = """
            select new com.paywatch.banking.dto.StatementLineDto(
                l.id, e.id, e.entryType, l.direction, l.amount, e.description, e.createdAt)
            from JournalLine l join l.entry e
            where l.accountId = :accountId
            order by l.id desc
            """,
            countQuery = "select count(l) from JournalLine l where l.accountId = :accountId")
    Page<StatementLineDto> findStatement(@Param("accountId") Long accountId, Pageable pageable);

    /** One statement = one consistent snapshot of both totals. */
    @Query(value = """
            select coalesce(sum(amount) filter (where direction = 'DEBIT'), 0)  as "totalDebits",
                   coalesce(sum(amount) filter (where direction = 'CREDIT'), 0) as "totalCredits"
            from journal_lines
            """, nativeQuery = true)
    TrialBalanceTotals totals();
}
