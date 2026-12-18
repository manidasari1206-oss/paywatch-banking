package com.paywatch.banking.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The database itself refuses broken ledger data, even if the Java code had a bug. */
class LedgerConstraintsIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionTemplate tx;

    private long insertEntry() {
        return jdbc.queryForObject("""
                insert into journal_entries (entry_type, description) values ('DEPOSIT', 'raw sql') returning id
                """, Long.class);
    }

    private void insertGlLine(long entryId, String direction, String amount) {
        jdbc.update("""
                insert into journal_lines (journal_entry_id, direction, amount, gl_account_id)
                values (?, ?, ?::numeric, (select id from gl_accounts where code = '1000'))
                """, entryId, direction, amount);
    }

    @Test
    void entryWithOnlyOneLineCannotBeCommitted() {
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            long id = insertEntry();
            insertGlLine(id, "DEBIT", "10.00");
        })).rootCause().hasMessageContaining("not balanced");
    }

    @Test
    void unbalancedEntryCannotBeCommitted() {
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            long id = insertEntry();
            insertGlLine(id, "DEBIT", "10.00");
            insertGlLine(id, "CREDIT", "9.00");
        })).rootCause().hasMessageContaining("not balanced");
    }

    @Test
    void ledgerLinesCannotBeUpdatedOrDeleted() {
        tx.executeWithoutResult(s -> {
            long id = insertEntry();
            insertGlLine(id, "DEBIT", "10.00");
            insertGlLine(id, "CREDIT", "10.00");
        });
        assertThatThrownBy(() -> jdbc.update("update journal_lines set amount = 99"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("delete from journal_lines"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("delete from journal_entries"))
                .hasMessageContaining("append-only");
    }
}
