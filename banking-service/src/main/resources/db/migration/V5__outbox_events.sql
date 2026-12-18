-- Transactional outbox: events are written in the SAME transaction as the business change,
-- then a background publisher sends them to Kafka and sets published_at.
CREATE TABLE outbox_events (
    id             UUID         PRIMARY KEY,           -- = eventId, also sent as a Kafka header
    aggregate_type VARCHAR(50)  NOT NULL,              -- e.g. Transfer
    aggregate_id   VARCHAR(64)  NOT NULL,              -- e.g. the transfer id
    event_type     VARCHAR(100) NOT NULL,              -- e.g. TransferCompleted
    partition_key  VARCHAR(64)  NOT NULL,              -- Kafka record key (from account)
    payload        JSONB        NOT NULL,
    correlation_id VARCHAR(64),
    created_at     TIMESTAMPTZ  NOT NULL,              -- set by the app at insert time, see OutboxWriter
    published_at   TIMESTAMPTZ,                        -- NULL = not yet acknowledged by Kafka
    attempts       INT          NOT NULL DEFAULT 0,
    last_error     TEXT
);

-- The publisher only ever looks at unpublished rows, oldest first
CREATE INDEX idx_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;

CREATE INDEX idx_outbox_aggregate ON outbox_events (aggregate_type, aggregate_id);
