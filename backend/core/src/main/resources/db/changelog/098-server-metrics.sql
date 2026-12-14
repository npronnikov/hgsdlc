--liquibase formatted sql
--changeset runtime:098-server-metrics
CREATE TABLE server_metric_samples (
    id UUID NOT NULL PRIMARY KEY,
    captured_at TIMESTAMP WITH TIME ZONE NOT NULL,
    cpu_percent DOUBLE PRECISION,
    mem_used_bytes BIGINT NOT NULL,
    mem_total_bytes BIGINT NOT NULL
);
CREATE INDEX idx_server_metric_samples_captured_at ON server_metric_samples (captured_at DESC);
