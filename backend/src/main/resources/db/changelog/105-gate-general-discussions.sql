-- liquibase formatted sql

-- changeset runtime:105-gate-general-discussions
-- Keep complete code roots and permit context-free general roots without sentinel values.
ALTER TABLE gate_review_comments ALTER COLUMN repository_alias DROP NOT NULL;
ALTER TABLE gate_review_comments ALTER COLUMN file_path DROP NOT NULL;
ALTER TABLE gate_review_comments ALTER COLUMN diff_side DROP NOT NULL;
ALTER TABLE gate_review_comments ALTER COLUMN base_sha DROP NOT NULL;
ALTER TABLE gate_review_comments ALTER COLUMN head_sha DROP NOT NULL;
ALTER TABLE gate_review_comments ALTER COLUMN start_line DROP NOT NULL;
ALTER TABLE gate_review_comments ALTER COLUMN start_column DROP NOT NULL;
ALTER TABLE gate_review_comments ALTER COLUMN end_line DROP NOT NULL;
ALTER TABLE gate_review_comments ALTER COLUMN end_column DROP NOT NULL;
ALTER TABLE gate_review_comments ALTER COLUMN selected_text DROP NOT NULL;
ALTER TABLE gate_review_comments DROP CONSTRAINT ck_gate_review_comment_side;
ALTER TABLE gate_review_comments ADD CONSTRAINT ck_gate_review_comment_context CHECK (
    (repository_alias IS NULL
        AND file_path IS NULL
        AND diff_side IS NULL
        AND base_sha IS NULL
        AND head_sha IS NULL
        AND start_line IS NULL
        AND start_column IS NULL
        AND end_line IS NULL
        AND end_column IS NULL
        AND selected_text IS NULL)
    OR
    (repository_alias IS NOT NULL
        AND file_path IS NOT NULL
        AND diff_side IS NOT NULL
        AND base_sha IS NOT NULL
        AND head_sha IS NOT NULL
        AND start_line IS NOT NULL
        AND start_column IS NOT NULL
        AND end_line IS NOT NULL
        AND end_column IS NOT NULL
        AND selected_text IS NOT NULL
        AND diff_side IN ('BASE', 'HEAD'))
);
