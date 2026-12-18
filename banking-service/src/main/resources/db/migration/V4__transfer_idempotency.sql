-- Idempotency for POST /transfers. Old rows keep NULL in both columns.
ALTER TABLE transfers
    ADD COLUMN idempotency_key VARCHAR(64),
    ADD COLUMN request_hash    CHAR(64);   -- SHA-256 hex of from|to|amount

-- One owning row per key. FAILED rows are left out on purpose: a failed request frees the key, and the
-- client's retry must be able to insert its own row with the same key. NULLs never collide.
CREATE UNIQUE INDEX ux_transfers_idempotency_key
    ON transfers (idempotency_key)
    WHERE status <> 'FAILED';

-- Plain index to find every attempt for a key, FAILED ones included
CREATE INDEX idx_transfers_idempotency_key_all ON transfers (idempotency_key);
