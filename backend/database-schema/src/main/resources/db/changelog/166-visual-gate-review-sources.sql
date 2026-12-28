-- liquibase formatted sql

-- changeset runtime:166-visual-gate-review-sources
ALTER TABLE gate_review_comments DROP CONSTRAINT ck_gate_review_comment_context;
ALTER TABLE gate_review_comments ADD CONSTRAINT ck_gate_review_comment_context CHECK (
    (context_type = 'GENERAL' AND visual_context_json IS NULL AND repository_alias IS NULL AND file_path IS NULL AND diff_side IS NULL AND base_sha IS NULL AND head_sha IS NULL AND artifact_path IS NULL AND artifact_content_sha256 IS NULL AND producer_node_id IS NULL AND producer_node_execution_id IS NULL AND producer_attempt_no IS NULL AND start_line IS NULL AND start_column IS NULL AND end_line IS NULL AND end_column IS NULL AND selected_text IS NULL)
    OR (context_type = 'CODE' AND visual_context_json IS NULL AND repository_alias IS NOT NULL AND file_path IS NOT NULL AND diff_side IS NOT NULL AND base_sha IS NOT NULL AND head_sha IS NOT NULL AND diff_side IN ('BASE', 'HEAD') AND artifact_path IS NULL AND artifact_content_sha256 IS NULL AND producer_node_id IS NULL AND producer_node_execution_id IS NULL AND producer_attempt_no IS NULL AND start_line IS NOT NULL AND start_column IS NOT NULL AND end_line IS NOT NULL AND end_column IS NOT NULL AND selected_text IS NOT NULL)
    OR (context_type = 'RUN_ARTIFACT' AND visual_context_json IS NULL AND repository_alias IS NULL AND file_path IS NULL AND diff_side IS NULL AND base_sha IS NULL AND head_sha IS NULL AND artifact_path IS NOT NULL AND artifact_content_sha256 IS NOT NULL AND start_line IS NOT NULL AND start_column IS NOT NULL AND end_line IS NOT NULL AND end_column IS NOT NULL AND selected_text IS NOT NULL)
    OR (context_type = 'VISUAL' AND visual_context_json IS NOT NULL AND start_line IS NULL AND start_column IS NULL AND end_line IS NULL AND end_column IS NULL AND (
        (repository_alias IS NOT NULL AND file_path IS NOT NULL AND diff_side IN ('BASE', 'HEAD') AND diff_side IS NOT NULL AND base_sha IS NOT NULL AND head_sha IS NOT NULL AND artifact_path IS NULL AND artifact_content_sha256 IS NULL AND producer_node_id IS NULL AND producer_node_execution_id IS NULL AND producer_attempt_no IS NULL)
        OR (repository_alias IS NULL AND file_path IS NULL AND diff_side IS NULL AND base_sha IS NULL AND head_sha IS NULL AND artifact_path IS NOT NULL AND artifact_content_sha256 IS NOT NULL AND producer_node_id IS NOT NULL AND producer_node_execution_id IS NOT NULL AND producer_attempt_no IS NOT NULL)
    ))
);
