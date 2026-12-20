--liquibase formatted sql

--changeset hgd:164-webhook-secret-store
ALTER TABLE outbound_hook ADD COLUMN secret_ref VARCHAR(255);
ALTER TABLE outbound_hook DROP COLUMN token;

ALTER TABLE notification_deliveries ADD COLUMN pause_reason VARCHAR(64);
ALTER TABLE notification_deliveries ADD COLUMN paused_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE notification_deliveries ADD CONSTRAINT chk_notification_delivery_pause CHECK (
    (pause_reason IS NULL AND paused_at IS NULL)
    OR (pause_reason IS NOT NULL AND pause_reason = 'SECRET_UNAVAILABLE' AND paused_at IS NOT NULL
        AND lease_token IS NULL AND lease_until IS NULL)
);
DROP INDEX idx_notification_delivery_due;
CREATE INDEX idx_notification_delivery_due ON notification_deliveries(pause_reason, next_attempt_at, lease_until, id);
CREATE INDEX idx_notification_delivery_paused_hook ON notification_deliveries(hook_id, pause_reason);
