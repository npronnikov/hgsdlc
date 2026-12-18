--liquibase formatted sql

--changeset hgd:154-notification-deliveries
CREATE TABLE notification_deliveries (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    hook_id UUID NOT NULL REFERENCES outbound_hook(id) ON DELETE CASCADE,
    event VARCHAR(64) NOT NULL,
    payload_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    lease_token UUID,
    lease_until TIMESTAMP WITH TIME ZONE,
    CHECK ((lease_token IS NULL) = (lease_until IS NULL))
);
CREATE INDEX idx_notification_delivery_due ON notification_deliveries(next_attempt_at, lease_until, id);
CREATE INDEX idx_notification_delivery_run ON notification_deliveries(run_id);
CREATE INDEX idx_notification_delivery_hook ON notification_deliveries(hook_id);
