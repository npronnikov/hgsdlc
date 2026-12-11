-- liquibase formatted sql

-- changeset runtime:103-gate-role-review
-- UUID user references are durable snapshots, intentionally without FKs to users.
CREATE TABLE gate_review_cycles (
    id UUID PRIMARY KEY,
    gate_id UUID NOT NULL,
    initial_verdict VARCHAR(16) NOT NULL,
    initial_decision_payload_json TEXT,
    initiated_by_user_id UUID NOT NULL,
    initiated_by_username VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    completed_at TIMESTAMP WITH TIME ZONE,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_gate_review_cycle_gate FOREIGN KEY (gate_id) REFERENCES gate_instances(id) ON DELETE CASCADE,
    CONSTRAINT uq_gate_review_cycle_gate UNIQUE (gate_id),
    CONSTRAINT uq_gate_review_cycle_id_gate UNIQUE (id, gate_id),
    CONSTRAINT ck_gate_review_cycle_verdict CHECK (initial_verdict IN ('APPROVE', 'REWORK')),
    CONSTRAINT ck_gate_review_cycle_status CHECK (status IN ('IN_PROGRESS', 'COMPLETED_UNANIMOUS', 'RETURNED_TO_ASSIGNEE'))
);

CREATE TABLE gate_review_slots (
    id UUID PRIMARY KEY,
    review_cycle_id UUID NOT NULL,
    reviewer_role VARCHAR(64) NOT NULL,
    reviewer_user_id UUID,
    reviewer_username VARCHAR(128),
    status VARCHAR(32) NOT NULL,
    decision_comment TEXT,
    claimed_at TIMESTAMP WITH TIME ZONE,
    decided_at TIMESTAMP WITH TIME ZONE,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_gate_review_slot_cycle FOREIGN KEY (review_cycle_id) REFERENCES gate_review_cycles(id) ON DELETE CASCADE,
    CONSTRAINT uq_gate_review_slot_cycle_role UNIQUE (review_cycle_id, reviewer_role),
    CONSTRAINT ck_gate_review_slot_role CHECK (reviewer_role IN ('PRODUCT_OWNER', 'TEAM_MEMBER', 'DEV', 'QA', 'SA')),
    CONSTRAINT ck_gate_review_slot_status CHECK (status IN ('PENDING', 'IN_PROGRESS', 'APPROVED', 'REWORK_REQUESTED'))
);

CREATE TABLE gate_review_comments (
    id UUID PRIMARY KEY,
    gate_id UUID NOT NULL,
    review_cycle_id UUID,
    author_user_id UUID NOT NULL,
    author_username VARCHAR(128) NOT NULL,
    author_role VARCHAR(64) NOT NULL,
    repository_alias VARCHAR(255) NOT NULL,
    file_path VARCHAR(2048) NOT NULL,
    diff_side VARCHAR(16) NOT NULL,
    base_sha VARCHAR(64) NOT NULL,
    head_sha VARCHAR(64) NOT NULL,
    start_line INT NOT NULL,
    start_column INT NOT NULL,
    end_line INT NOT NULL,
    end_column INT NOT NULL,
    selected_text TEXT NOT NULL,
    body TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    client_request_id UUID NOT NULL,
    CONSTRAINT fk_gate_review_comment_gate FOREIGN KEY (gate_id) REFERENCES gate_instances(id) ON DELETE CASCADE,
    CONSTRAINT fk_gate_review_comment_cycle_gate FOREIGN KEY (review_cycle_id, gate_id) REFERENCES gate_review_cycles(id, gate_id) ON DELETE CASCADE,
    CONSTRAINT uq_gate_review_comment_request UNIQUE (gate_id, author_user_id, client_request_id),
    CONSTRAINT ck_gate_review_comment_side CHECK (diff_side IN ('BASE', 'HEAD'))
);

CREATE INDEX idx_gate_review_comments_gate_time_id ON gate_review_comments (gate_id, created_at, id);
