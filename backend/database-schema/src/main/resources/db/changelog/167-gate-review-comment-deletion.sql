-- liquibase formatted sql

-- changeset runtime:167-gate-review-comment-deletion
ALTER TABLE gate_review_comments ADD COLUMN deleted_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE gate_review_replies ADD COLUMN deleted_at TIMESTAMP WITH TIME ZONE;
