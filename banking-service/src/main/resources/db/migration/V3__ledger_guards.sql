-- Ledger lines are append-only: block UPDATE and DELETE.
CREATE FUNCTION forbid_ledger_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger rows are append-only (% on %)', TG_OP, TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_lines_append_only
    BEFORE UPDATE OR DELETE ON journal_lines
    FOR EACH ROW EXECUTE FUNCTION forbid_ledger_change();

CREATE TRIGGER trg_entries_append_only
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION forbid_ledger_change();

-- Every journal entry needs >= 2 lines and debits = credits.
-- Deferred: checked at COMMIT, after all lines of the entry have been inserted.
CREATE FUNCTION check_entry_balanced() RETURNS trigger AS $$
DECLARE
    total_debit  NUMERIC;
    total_credit NUMERIC;
    line_count   INT;
BEGIN
    SELECT COALESCE(SUM(amount) FILTER (WHERE direction = 'DEBIT'), 0),
           COALESCE(SUM(amount) FILTER (WHERE direction = 'CREDIT'), 0),
           COUNT(*)
      INTO total_debit, total_credit, line_count
      FROM journal_lines
     WHERE journal_entry_id = NEW.journal_entry_id;

    IF line_count < 2 OR total_debit <> total_credit THEN
        RAISE EXCEPTION 'journal entry % is not balanced (lines=%, debit=%, credit=%)',
            NEW.journal_entry_id, line_count, total_debit, total_credit;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_entry_balanced
    AFTER INSERT ON journal_lines
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_entry_balanced();
