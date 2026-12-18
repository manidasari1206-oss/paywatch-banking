-- verify-after-load.sql: checks to run in DBeaver around a load test (scripts/load-test.ps1).
--
-- HOW TO USE
--   1. Open a SQL editor on the banking_db connection. Keep THIS SAME EDITOR TAB (and its connection) open
--      for the whole test: the snapshot below is a TEMP table, it only exists in this session and disappears
--      when the connection closes. It never touches the schema, so it is safe.
--      If you lose it, write down the numbers printed by section 0 instead.
--   2. BEFORE the load: select only section 0 and run it as a script (Alt+X).
--   3. Run the load.
--   4. AFTER the load: run sections A-D one at a time (select a section, Ctrl+Enter runs one statement,
--      Alt+X runs all selected statements).
--   5. Section E is for recon_db and notification_db (other databases): see the notes there.
--
-- Change the two account numbers in section 0 if you use -PairA / -PairB. Nothing else needs editing.
-- Banking-side statements below are read-only.


-- ===========================================================================================
-- 0. SNAPSHOT: run BEFORE the load (banking_db).
--    Healthy: two rows with the balances you expect, and the taken_at / last_transfer_id values
--    that sections D and E use.
-- ===========================================================================================
DROP TABLE IF EXISTS load_snapshot;

CREATE TEMP TABLE load_snapshot AS
SELECT now()                                                  AS taken_at,
       (SELECT coalesce(max(id), 0) FROM transfers)           AS last_transfer_id,
       a.account_number,
       a.balance
  FROM accounts a
 WHERE a.account_number IN ('ACC-1003', 'ACC-1004');          -- <-- your test pair

SELECT * FROM load_snapshot ORDER BY account_number;
-- Healthy: exactly 2 rows. If you see 0 or 1 rows, an account number is wrong.
-- Write down last_transfer_id and taken_at: section E needs them.


-- ===========================================================================================
-- A. BALANCES OF THE TEST PAIR, before vs after.
--    Healthy: total_delta = 0 in BOTH modes, because money only moves between the two accounts.
--    mixed:   each account's delta is 0 (or one Amount if Total is odd, the extra one went A->B).
--    hotspot: A went down by Total x Amount (completed ones only), B went up by the same.
--    Money is lost or created if total_delta is not 0 while nothing else was transferring on these accounts.
-- ===========================================================================================
SELECT s.account_number,
       s.balance                AS balance_before,
       a.balance                AS balance_after,
       a.balance - s.balance    AS delta
  FROM load_snapshot s
  JOIN accounts a ON a.account_number = s.account_number
UNION ALL
SELECT 'TOTAL', sum(s.balance), sum(a.balance), sum(a.balance) - sum(s.balance)
  FROM load_snapshot s
  JOIN accounts a ON a.account_number = s.account_number
 ORDER BY 1;


-- ===========================================================================================
-- B. EVERY ACCOUNT: balance must equal the balance rebuilt from the ledger (journal_lines).
--    CREDIT adds, DEBIT subtracts. Same rule as the reconciliation-service BALANCE_DRIFT check.
--    Healthy: ZERO rows.
-- ===========================================================================================
SELECT a.account_number,
       a.balance AS account_balance,
       coalesce(sum(CASE WHEN l.direction = 'CREDIT' THEN l.amount ELSE -l.amount END), 0) AS ledger_balance
  FROM accounts a
  LEFT JOIN journal_lines l ON l.account_id = a.id
 GROUP BY a.id, a.account_number, a.balance
HAVING a.balance <> coalesce(sum(CASE WHEN l.direction = 'CREDIT' THEN l.amount ELSE -l.amount END), 0);


-- ===========================================================================================
-- C. DEBITS = CREDITS.
-- C1. Whole ledger. Healthy: one row, difference = 0.
-- ===========================================================================================
SELECT coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0)  AS total_debits,
       coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0) AS total_credits,
       coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0)
     - coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0) AS difference
  FROM journal_lines;

-- C2. Each journal entry on its own (a transfer posts one debit line and one credit line).
--     Healthy: ZERO rows.
SELECT journal_entry_id,
       sum(amount) FILTER (WHERE direction = 'DEBIT')  AS debits,
       sum(amount) FILTER (WHERE direction = 'CREDIT') AS credits
  FROM journal_lines
 GROUP BY journal_entry_id
HAVING coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0)
    <> coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0);


-- ===========================================================================================
-- D. TRANSFERS vs OUTBOX (only what happened since the snapshot).
-- D1. Healthy: completed_transfers = outbox_rows (one event per completed transfer, none for rejected or
--     failed ones). Every unpublished row must reach 0: with Kafka up it takes about a second;
--     after a Kafka outage the publisher backs off, wait up to ~30 s and run it again.
--     outbox_with_retries > 0 is normal after a Kafka outage (the row was sent more than once, so
--     consumers may have seen duplicates, which they ignore by eventId).
-- ===========================================================================================
SELECT (SELECT count(*) FROM transfers
         WHERE id > (SELECT max(last_transfer_id) FROM load_snapshot) AND status = 'COMPLETED')      AS completed_transfers,
       (SELECT count(*) FROM outbox_events
         WHERE aggregate_type = 'Transfer'
           AND aggregate_id::bigint > (SELECT max(last_transfer_id) FROM load_snapshot))             AS outbox_rows,
       (SELECT count(*) FROM outbox_events WHERE published_at IS NULL)                               AS unpublished_outbox_rows,
       (SELECT count(*) FROM outbox_events
         WHERE aggregate_type = 'Transfer' AND attempts > 0
           AND aggregate_id::bigint > (SELECT max(last_transfer_id) FROM load_snapshot))             AS outbox_with_retries;

-- D2. Outcome of every attempt since the snapshot.
--     Healthy: mostly COMPLETED. REJECTED = business rule (e.g. not enough money), expected only if you
--     sent too much. FAILED = something broke and was rolled back: should be 0 unless you ran a failure
--     experiment (Postgres stopped).
SELECT t.status, count(*) AS attempts
  FROM transfers t
 WHERE t.id > (SELECT max(last_transfer_id) FROM load_snapshot)
 GROUP BY t.status
 ORDER BY t.status;

-- D3. The same Idempotency-Key must never own two live rows. Healthy: ZERO rows.
SELECT idempotency_key, count(*) AS rows_owning_the_key
  FROM transfers
 WHERE idempotency_key IS NOT NULL AND status <> 'FAILED'
 GROUP BY idempotency_key
HAVING count(*) > 1;

-- D4. Events that are still waiting (oldest first). Healthy: ZERO rows once the load is over and Kafka is up.
SELECT id, aggregate_id AS transfer_id, attempts, created_at, left(last_error, 80) AS last_error
  FROM outbox_events
 WHERE published_at IS NULL
 ORDER BY created_at
 LIMIT 20;


-- ===========================================================================================
-- E. THE OTHER SERVICES (other databases, so they need another connection or "Set active catalog").
--    Postgres cannot join across databases, so compare the numbers by hand.
--    Replace <LAST_TRANSFER_ID> and <TAKEN_AT> with the values printed by section 0, for example
--    42 and '2026-12-15 10:05:03+00'. Select the lines of one statement, press Ctrl+/ to remove the
--    comment marks, then Ctrl+Enter.
--
--  E1. recon_db: events stored by reconciliation-service.
--      Healthy: the number equals completed_transfers from D1 (Kafka delivers at least once, and the
--      primary key event_id removes duplicates, so never more).
--
--        SELECT count(*) AS events_for_this_load
--          FROM received_events
--         WHERE transfer_id > <LAST_TRANSFER_ID>;
--
--  E2. notification_db: one processed_events row per event, two notifications per event (DEBIT + CREDIT).
--      Healthy: events = completed_transfers, notifications = 2 x events.
--      The rate limit (3 per minute per account in the local profile) turns most of them into SUPPRESSED
--      during a load: that is expected, they are still saved. They are all SENT if Redis was down
--      (the limiter fails open).
--
--        SELECT (SELECT count(*) FROM processed_events WHERE processed_at >= <TAKEN_AT>) AS events,
--               (SELECT count(*) FROM notifications    WHERE created_at   >= <TAKEN_AT>) AS notifications;
--
--        SELECT status, count(*) FROM notifications WHERE created_at >= <TAKEN_AT> GROUP BY status;
--
--      If events is lower than completed_transfers, notification-service is still catching up
--      (look at consumer lag) or a record went to the dead-letter topic (look at the "Dead-lettered
--      records" panel). Run it again after a minute.
--
--  E3. recon_db: what reconciliation found. Runs happen every 60 s (or POST /api/v1/reconciliation/run),
--      and only transfers older than 20 s (local profile) are compared.
--
--        SELECT id, trigger, status, transfers_checked, events_checked, matched, discrepancies_found,
--               started_at, error
--          FROM recon_runs ORDER BY id DESC LIMIT 5;
--
--        SELECT id, type, discrepancy_key, status, first_seen_run_id, last_seen_at, resolved_at
--          FROM discrepancies
--         WHERE last_seen_at >= <TAKEN_AT>
--         ORDER BY id DESC;
--
--      What to expect right after a load:
--        - MISSING_EVENT:transfer:<id> for a few transfers is FINE if the event was slower than 20 s
--          (a busy consumer, or Kafka was stopped). It must turn RESOLVED within one or two runs after
--          the event arrives (status RESOLVED, resolved_at filled).
--        - Anything still OPEN 2-3 minutes after everything is drained is a real problem. The one
--          exception: an event that went to the dead-letter topic never arrives, so its MISSING_EVENT
--          stays OPEN (there is no replay tool yet).
--        - BALANCE_DRIFT, UNBALANCED_LEDGER, MISMATCH, PHANTOM_EVENT should never appear.
--          The run reads everything from one database snapshot, so a BALANCE_DRIFT with B and C clean
--          would be a bug in the check, not a sign of lost money.
--
--        SELECT type, status, count(*) FROM discrepancies GROUP BY type, status ORDER BY type, status;
-- ===========================================================================================
