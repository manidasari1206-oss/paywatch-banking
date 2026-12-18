-- Step 2D: an alert over the per-account rate limit is still recorded, but with status SUPPRESSED (not sent).
-- notifications_status_check is the name Postgres generated for the inline CHECK in V1.
ALTER TABLE notifications DROP CONSTRAINT notifications_status_check;
ALTER TABLE notifications ADD CONSTRAINT notifications_status_check CHECK (status IN ('SENT', 'SUPPRESSED'));

-- GET /notifications?account=...&status=...
CREATE INDEX idx_notifications_account_status ON notifications (recipient_account, status, created_at DESC, id DESC);
