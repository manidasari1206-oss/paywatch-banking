-- W3C traceparent of the request that created the event, so the later publish stays in the same trace.
-- NULL for older rows and when tracing is off.
ALTER TABLE outbox_events ADD COLUMN traceparent VARCHAR(64);
