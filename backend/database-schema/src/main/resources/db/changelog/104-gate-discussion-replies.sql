-- liquibase formatted sql

-- changeset runtime:104-gate-discussion-replies
ALTER TABLE gate_review_comments ADD CONSTRAINT uq_gate_review_comment_id_gate UNIQUE (id, gate_id);
CREATE TABLE gate_review_replies (
    id UUID PRIMARY KEY,
    gate_id UUID NOT NULL,
    root_comment_id UUID NOT NULL,
    author_user_id UUID NOT NULL,
    author_username VARCHAR(128) NOT NULL,
    author_role VARCHAR(64) NOT NULL,
    body TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    client_request_id UUID NOT NULL,
    CONSTRAINT fk_gate_review_reply_root_gate FOREIGN KEY (root_comment_id, gate_id)
        REFERENCES gate_review_comments(id, gate_id) ON DELETE CASCADE,
    CONSTRAINT uq_gate_review_reply_request UNIQUE (gate_id, author_user_id, client_request_id)
);
CREATE INDEX idx_gate_review_replies_gate_time_id ON gate_review_replies (gate_id, created_at, id);
