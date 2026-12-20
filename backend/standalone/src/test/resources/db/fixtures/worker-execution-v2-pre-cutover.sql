-- Populate the old database through its normal table and FK constraints.
CREATE FUNCTION pg_temp.fixture_id(name text) RETURNS uuid LANGUAGE SQL IMMUTABLE AS 'SELECT md5(name)::uuid';

INSERT INTO teams (id, name, status, created_at, updated_at)
VALUES (pg_temp.fixture_id('team'), 'Migration Team', 'ACTIVE', now(), now());
INSERT INTO users (id, username, display_name, team_id, created_at) VALUES
  (pg_temp.fixture_id('user'), 'migration-test', 'Migration User', pg_temp.fixture_id('team'), now());
INSERT INTO user_roles (user_id, role) VALUES (pg_temp.fixture_id('user'), 'SYSTEM_ADMIN');
INSERT INTO user_identity_links (id, user_id, issuer, subject, linked_at) VALUES
  (pg_temp.fixture_id('identity'), pg_temp.fixture_id('user'), 'https://id.invalid', 'migration-subject', now());
-- Local sessions still use the historical raw token column and are reset by the full upgrade.
INSERT INTO sessions (id, user_id, token, expires_at, created_at) VALUES
  (pg_temp.fixture_id('session'), pg_temp.fixture_id('user'), 'fixture-session', now() + interval '1 day', now());
UPDATE auth_bootstrap_state SET status = 'CREATED', admin_user_id = pg_temp.fixture_id('user'), completed_at = now()
WHERE id = 1;

INSERT INTO scm_providers (id, name, scm_provider, created_at, updated_at)
VALUES (pg_temp.fixture_id('scm'), 'Fixture SCM', 'GITHUB', now(), now());
INSERT INTO projects (id, name, status, team_id, scm_provider_id, created_at, updated_at)
VALUES (pg_temp.fixture_id('project'), 'Migration Fixture', 'ACTIVE', pg_temp.fixture_id('team'),
        pg_temp.fixture_id('scm'), now(), now());
INSERT INTO project_repositories (id, project_id, alias, repo_url, default_branch, created_at, updated_at)
VALUES (pg_temp.fixture_id('repository'), pg_temp.fixture_id('project'), 'code',
        'https://scm.invalid/fixture/code.git', 'main', now(), now());
INSERT INTO project_publication_templates (project_id, publish_commit_message, publish_pr_title, publish_pr_body,
    human_approval_commit_message, takeover_snapshot_commit_message, created_at, updated_at)
VALUES (pg_temp.fixture_id('project'), 'Publish result', 'Fixture PR', 'Fixture body', 'Approved', 'Snapshot', now(), now());
INSERT INTO project_launch_profile (id, project_id, name, flow_canonical_name, publish_mode, gate_mode,
    created_by_user_id, created_by_username, created_at, updated_at)
VALUES (pg_temp.fixture_id('launch-profile'), pg_temp.fixture_id('project'), 'Default', 'fixture-flow@1.0',
        'pr', 'require_all_gates', pg_temp.fixture_id('user'), 'migration-test', now(), now());

INSERT INTO api_keys (id, name, key_prefix, key_hash, expires_at, created_at, created_by)
VALUES (pg_temp.fixture_id('api-key'), 'Fixture API key', 'testprefix', 'not-an-actual-api-key-hash',
        now() + interval '1 day', now(), 'migration-test');
INSERT INTO api_key_allowed_projects (api_key_id, project_id)
VALUES (pg_temp.fixture_id('api-key'), pg_temp.fixture_id('project')::text);

INSERT INTO flows (id, flow_id, version, canonical_name, status, title, start_node_id, flow_yaml, checksum,
    saved_by, saved_at, coding_agent, publication_status, published_pr_url, source_path, scope)
VALUES
  (pg_temp.fixture_id('flow'), 'fixture-flow', '1.0', 'fixture-flow@1.0', 'PUBLISHED', 'Fixture Flow', 'build',
   'start_node_id: build', 'sha256:3ff8604997772fd91b252b6083e0a4accc9a9d6cd299782c87aa03695c75d82e',
   'migration-test', now(), 'codex', 'PUBLISHED', NULL, 'flows/fixture-flow/1.0', 'organization'),
  (pg_temp.fixture_id('pending-flow'), 'fixture-flow', '2.0', 'fixture-flow@2.0', 'DRAFT', 'Pending Review', 'build',
   'start_node_id: build', NULL, 'migration-test', now(), 'codex', 'PUBLISHING',
   'https://scm.invalid/fixture/catalog/pull/42', 'flows/fixture-flow/2.0', 'team');
INSERT INTO skills (id, skill_id, version, canonical_name, status, skill_markdown, saved_by, saved_at, coding_agent, scope, checksum)
VALUES (pg_temp.fixture_id('skill'), 'fixture-skill', '1.0', 'fixture-skill@1.0',
        'PUBLISHED', '# Fixture skill', 'migration-test', now(), 'CODEX', 'organization',
        '1849625e593375d94e3baf5ce985dfca34d9a5be1fab4848f6520f9df8cbce13');
INSERT INTO skill_files (id, skill_version_id, path, role, media_type, is_executable, text_content, size_bytes, created_at, updated_at)
VALUES
  (pg_temp.fixture_id('skill-entrypoint'), pg_temp.fixture_id('skill'), 'SKILL.md', 'instruction', 'text/markdown',
   false, '# Fixture skill', octet_length('# Fixture skill'), now(), now()),
  (pg_temp.fixture_id('skill-script'), pg_temp.fixture_id('skill'), 'scripts/check.sh', 'script', 'text/x-shellscript',
   true, 'exit 0', octet_length('exit 0'), now(), now());
INSERT INTO subagents (id, subagent_id, version, canonical_name, status, name, description, coding_agent,
    definition_content, scope, saved_by, saved_at, checksum)
VALUES (pg_temp.fixture_id('subagent'), 'fixture-agent', '1.0', 'fixture-agent@1.0', 'DRAFT', 'Fixture Agent',
        'Draft instructions', 'CODEX', 'description = "Fixture agent"', 'team', 'migration-test', now(),
        'ddb2414918f97f489ddfeded75198adeaf59be4b9195aaf875b20dfb12e64441');
INSERT INTO tags (code, name, created_at, updated_at) VALUES ('fixture', 'Fixture tag', now(), now());
INSERT INTO system_settings (setting_key, setting_value, updated_at) VALUES ('fixture.setting', 'retained', now());
UPDATE system_settings SET setting_value = '41' WHERE setting_key = '_internal.settings_revision';

INSERT INTO publication_requests (id, entity_type, entity_id, version, canonical_name, author, status,
    approval_count, required_approvals, created_at, updated_at)
VALUES (pg_temp.fixture_id('publication'), 'FLOW', 'fixture-flow', '2.0', 'fixture-flow@2.0',
        'migration-test', 'PUBLISHING', 1, 1, now(), now());
INSERT INTO publication_approvals (id, request_id, approver, decision, created_at)
VALUES (pg_temp.fixture_id('approval'), pg_temp.fixture_id('publication'), 'reviewer', 'APPROVE', now());
INSERT INTO publication_jobs (id, request_id, entity_type, entity_id, version, status, step,
    attempt_no, branch_name, pr_url, pr_number, created_at)
VALUES (pg_temp.fixture_id('job'), pg_temp.fixture_id('publication'), 'FLOW', 'fixture-flow', '2.0', 'COMPLETED',
        'awaiting_merge', 1, 'fixture/catalog', 'https://scm.invalid/fixture/catalog/pull/42', 42, now());

INSERT INTO external_adapter_config (id, project_id, provider_type, display_name, active_display_name, config_yaml,
    config_sha256, secret_ref, status, created_at, updated_at)
SELECT 'fixture@adapter', pg_temp.fixture_id('project'), 'fixture', 'Fixture Adapter', 'Fixture Adapter',
       'name: fixture', repeat('a', 64), 'encdb://' || id, 'ACTIVE', now(), now()
FROM external_gate_secrets;
INSERT INTO mcp_server_settings (id, canonical_name, transport, config_json, required_env_json, created_at, updated_at, project_id)
VALUES (pg_temp.fixture_id('mcp-server'), 'fixture-mcp', 'stdio', '{}', '["FIXTURE"]', now(), now(), pg_temp.fixture_id('project'));
INSERT INTO mcp_server_secrets (id, server_id, binding_key, secret_value, created_at, updated_at)
VALUES (pg_temp.fixture_id('mcp-secret'), pg_temp.fixture_id('mcp-server'), 'FIXTURE', 'fixture-mcp-value', now(), now());
INSERT INTO outbound_hook (id, project_id, name, display_name, url, method, event, created_at)
VALUES (pg_temp.fixture_id('hook'), pg_temp.fixture_id('project'), 'fixture-hook', 'Fixture Hook',
        'https://hook.invalid/fixture', 'POST', 'RUN_COMPLETED', now());

INSERT INTO runs (id, project_id, target_branch, flow_canonical_name, flow_snapshot_json, status, current_node_id,
    feature_request, created_by, created_at, work_branch, gate_mode, launch_source)
SELECT pg_temp.fixture_id('run-' || status), pg_temp.fixture_id('project'), 'main', 'fixture-flow@1.0',
       '{}', status, 'build', 'Fixture feature', 'migration-test', now(), 'work-' || lower(status),
       'REQUIRE_ALL_GATES', 'RUN_CONSOLE'
FROM (VALUES ('QUEUED'), ('RUNNING'), ('SUCCEEDED'), ('WAITING_GATE')) old(status);
UPDATE projects SET last_run_id = pg_temp.fixture_id('run-RUNNING') WHERE id = pg_temp.fixture_id('project');
INSERT INTO run_schedules (id, project_id, flow_canonical_name, target_branch, feature_request, ai_session_mode,
    publish_mode, gate_mode, cron_expr, timezone, overlap_strategy, status, queue_one_pending, last_run_id,
    last_run_status, last_fire_at, next_fire_at, last_launch_error_code, last_launch_error_message,
    created_by, created_at, updated_at, resource_version)
VALUES (pg_temp.fixture_id('schedule'), pg_temp.fixture_id('project'), 'fixture-flow@1.0', 'main', 'Fixture schedule',
        'separate', 'pr', 'REQUIRE_ALL_GATES', '0 0 * * * *', 'UTC', 'QUEUE_ONE', 'ACTIVE', true,
        pg_temp.fixture_id('run-RUNNING'), 'RUNNING', now(), now() + interval '1 hour', 'FIXTURE_ERROR',
        'Previous error', 'migration-test', now(), now(), 3);

INSERT INTO node_executions (id, run_id, node_id, node_kind, attempt_no, status, started_at)
VALUES (pg_temp.fixture_id('attempt'), pg_temp.fixture_id('run-WAITING_GATE'), 'build', 'human_input', 1, 'WAITING_GATE', now());
INSERT INTO artifact_versions (id, run_id, node_id, artifact_key, path, scope, kind, created_at)
VALUES (pg_temp.fixture_id('artifact'), pg_temp.fixture_id('run-WAITING_GATE'), 'build', 'report', 'output.txt',
        'RUN', 'FILE', now());
INSERT INTO audit_events (id, run_id, event_type, event_time, actor_type)
VALUES (pg_temp.fixture_id('audit'), pg_temp.fixture_id('run-WAITING_GATE'), 'node_execution_started', now(), 'SYSTEM');
INSERT INTO gate_instances (id, run_id, node_execution_id, node_id, gate_kind, status, opened_at)
VALUES (pg_temp.fixture_id('gate'), pg_temp.fixture_id('run-WAITING_GATE'), pg_temp.fixture_id('attempt'),
        'build', 'HUMAN_INPUT', 'AWAITING_INPUT', now());
INSERT INTO gate_review_cycles (id, gate_id, initial_verdict, initiated_by_user_id, initiated_by_username, status, started_at)
VALUES (pg_temp.fixture_id('cycle'), pg_temp.fixture_id('gate'), 'REWORK', pg_temp.fixture_id('user'),
        'migration-test', 'IN_PROGRESS', now());
INSERT INTO gate_review_slots (id, review_cycle_id, reviewer_role, status)
VALUES (pg_temp.fixture_id('slot'), pg_temp.fixture_id('cycle'), 'QA', 'PENDING');
INSERT INTO gate_review_comments (id, gate_id, review_cycle_id, author_user_id, author_username, author_role,
    body, created_at, client_request_id, context_type)
VALUES (pg_temp.fixture_id('comment'), pg_temp.fixture_id('gate'), pg_temp.fixture_id('cycle'),
        pg_temp.fixture_id('user'), 'migration-test', 'QA', 'Fixture review', now(), pg_temp.fixture_id('comment-request'), 'GENERAL');
INSERT INTO gate_review_replies (id, gate_id, root_comment_id, author_user_id, author_username, author_role, body,
    created_at, client_request_id)
VALUES (pg_temp.fixture_id('reply'), pg_temp.fixture_id('gate'), pg_temp.fixture_id('comment'), pg_temp.fixture_id('user'),
        'migration-test', 'QA', 'Fixture reply', now(), pg_temp.fixture_id('reply-request'));

INSERT INTO assistant_conversations (id, owner_user_id, created_at, updated_at)
VALUES (pg_temp.fixture_id('chat'), pg_temp.fixture_id('user'), now(), now());
INSERT INTO assistant_chat_messages (id, conversation_id, role, content, created_at)
VALUES (pg_temp.fixture_id('message'), pg_temp.fixture_id('chat'), 'USER', 'Fixture question', now());
INSERT INTO assistant_proposals (id, conversation_id, owner_user_id, type, title, payload_json, status, created_at)
VALUES (pg_temp.fixture_id('proposal'), pg_temp.fixture_id('chat'), pg_temp.fixture_id('user'),
        'EDIT', 'Fixture proposal', '{}', 'PENDING', now());
INSERT INTO gate_conversation_link (gate_id, conversation_id, created_at)
VALUES (pg_temp.fixture_id('gate'), pg_temp.fixture_id('chat'), now());

INSERT INTO benchmark_baskets (id, project_id, reference_flow, repository_aliases_json, created_by, created_at, updated_at)
VALUES (pg_temp.fixture_id('basket'), pg_temp.fixture_id('project'), 'fixture-flow@1.0', '["code"]', 'migration-test', now(), now());
INSERT INTO benchmark_basket_cases (id, basket_id, source_run_id, source_run_uuid, source_snapshot_hash,
    source_manifest_json, feature_request, checked_at, health_status, created_at)
VALUES (pg_temp.fixture_id('basket-case'), pg_temp.fixture_id('basket'), pg_temp.fixture_id('run-SUCCEEDED'),
        pg_temp.fixture_id('run-SUCCEEDED'), repeat('b', 64), '{}', 'Fixture feature', now(), 'HEALTHY', now());
INSERT INTO benchmarks (id, project_id, basket_id, config_json, created_by, created_at, updated_at)
VALUES (pg_temp.fixture_id('benchmark'), pg_temp.fixture_id('project'), pg_temp.fixture_id('basket'), '{}',
        'migration-test', now(), now());
INSERT INTO benchmark_runs (id, project_id, basket_id, reference_flow, challenger_flow, comparison_mode, gate_mode, status,
    config_json, created_by, created_at, benchmark_id)
VALUES (pg_temp.fixture_id('benchmark-run'), pg_temp.fixture_id('project'), pg_temp.fixture_id('basket'),
        'fixture-flow@1.0', 'fixture-flow@2.0', 'PAIRED', 'AUTOMATIC', 'RUNNING', '{}',
        'migration-test', now(), pg_temp.fixture_id('benchmark'));
INSERT INTO benchmark_run_cases (id, benchmark_run_id, ordinal, source_run_id, source_run_uuid, candidate_run_id,
    candidate_run_uuid, source_manifest_json, feature_request, status, availability_status)
VALUES (pg_temp.fixture_id('benchmark-case'), pg_temp.fixture_id('benchmark-run'), 1, pg_temp.fixture_id('run-SUCCEEDED'),
        pg_temp.fixture_id('run-SUCCEEDED'), pg_temp.fixture_id('run-RUNNING'), pg_temp.fixture_id('run-RUNNING'),
        '{}', 'Fixture feature', 'RUNNING', 'AVAILABLE');
INSERT INTO benchmark_judge_configs (id, benchmark_run_id, name, model, instruction, skills_json, subagents_json, schema_json,
    schema_hash, created_at)
VALUES (pg_temp.fixture_id('judge'), pg_temp.fixture_id('benchmark-run'), 'Fixture judge', 'model',
        'Compare fixture results', '[]', '[]', '{}', repeat('c', 64), now());
UPDATE benchmark_runs SET judge_config_id = pg_temp.fixture_id('judge') WHERE id = pg_temp.fixture_id('benchmark-run');
INSERT INTO benchmark_case_evidence (id, run_case_id, root_path, manifest_json, manifest_sha256, created_at)
VALUES (pg_temp.fixture_id('evidence'), pg_temp.fixture_id('benchmark-case'), 'evidence/benchmark', '{}', repeat('d', 64), now());
INSERT INTO benchmark_evaluations (id, run_case_id, judge_config_id, attempt_no, status, schema_hash, model, instruction_hash,
    skills_json, subagents_json, created_at)
VALUES (pg_temp.fixture_id('evaluation'), pg_temp.fixture_id('benchmark-case'), pg_temp.fixture_id('judge'), 1, 'SUCCEEDED',
        repeat('c', 64), 'model', repeat('e', 64), '[]', '[]', now());
INSERT INTO benchmark_process_metrics (id, run_case_id, metrics_json, computed_at)
VALUES (pg_temp.fixture_id('case-metric'), pg_temp.fixture_id('benchmark-case'), '{}', now());
INSERT INTO benchmark_comparison_snapshots (id, benchmark_run_id, version_no, schema_hash, evaluation_ids_json, summary_json, created_at)
VALUES (pg_temp.fixture_id('comparison'), pg_temp.fixture_id('benchmark-run'), 1, repeat('c', 64), '[]', '{}', now());
INSERT INTO benchmark_recommendations (id, benchmark_run_id, comparison_snapshot_id, reason, created_at)
VALUES (pg_temp.fixture_id('recommendation'), pg_temp.fixture_id('benchmark-run'), pg_temp.fixture_id('comparison'), 'Fixture reason', now());
INSERT INTO benchmark_user_decisions (id, recommendation_id, decision, decided_by, decided_at)
VALUES (pg_temp.fixture_id('benchmark-decision'), pg_temp.fixture_id('recommendation'), 'ACCEPTED', 'migration-test', now());

INSERT INTO run_external_gate_binding (id, run_id, node_id, adapter_id, config_yaml, config_sha256, binding_source, bound_at)
VALUES (pg_temp.fixture_id('binding'), pg_temp.fixture_id('run-WAITING_GATE'), 'build', 'fixture@adapter',
        'name: fixture', repeat('a', 64), 'USER_SELECTED', now());
INSERT INTO external_gate_execution (id, run_id, node_execution_id, node_id, binding_id, adapter_id,
    provider_type, completion_mode, status, deadline_at, started_at, updated_at)
VALUES (pg_temp.fixture_id('external-execution'), pg_temp.fixture_id('run-WAITING_GATE'), pg_temp.fixture_id('attempt'),
        'build', pg_temp.fixture_id('binding'), 'fixture@adapter', 'fixture', 'POLLING', 'WAITING',
        now() + interval '1 hour', now(), now());
INSERT INTO external_gate_exchange (id, execution_id, sequence_no, direction, exchange_type, request_method, request_url, created_at)
VALUES (pg_temp.fixture_id('external-exchange'), pg_temp.fixture_id('external-execution'), 1, 'OUTBOUND', 'POLL',
        'GET', 'https://gate.invalid/status', now());
UPDATE external_gate_execution SET terminal_exchange_id = pg_temp.fixture_id('external-exchange')
WHERE id = pg_temp.fixture_id('external-execution');
INSERT INTO external_gate_callback (id, run_id, execution_id, status, created_at)
VALUES (pg_temp.fixture_id('external-callback'), pg_temp.fixture_id('run-WAITING_GATE'),
        pg_temp.fixture_id('external-execution'), 'RECEIVED', now());

INSERT INTO debug_continuations (id, run_id, request_key, checkpoint_node_execution_id, draft_resource_version,
    frozen_payload_json, status, created_at, updated_at)
VALUES (pg_temp.fixture_id('debug'), pg_temp.fixture_id('run-WAITING_GATE'), 'fixture-request', pg_temp.fixture_id('attempt'),
        1, '{}', 'PREPARED', now(), now());
INSERT INTO failure_snapshot_operations (id, run_id, request_key, branch_name, requested_by, status,
    repository_states_json, created_at, updated_at)
VALUES (pg_temp.fixture_id('failure-snapshot'), pg_temp.fixture_id('run-WAITING_GATE'), 'fixture-snapshot', 'failure-branch',
        'migration-test', 'CREATED', '{}', now(), now());
INSERT INTO idempotency_keys (id, idempotency_key, scope, request_hash, response_json, created_at)
VALUES (pg_temp.fixture_id('receipt'), 'fixture-idempotency', 'RUN', repeat('f', 64), '{"run_id":"old"}', now());
INSERT INTO outbound_hook_record (id, run_id, hook_id, event, payload_json, fired_at)
VALUES (pg_temp.fixture_id('hook-record'), pg_temp.fixture_id('run-SUCCEEDED'), pg_temp.fixture_id('hook'), 'RUN_COMPLETED', '{}', now());
INSERT INTO run_outbound_hook (id, run_id, hook_id)
VALUES (pg_temp.fixture_id('run-hook'), pg_temp.fixture_id('run-SUCCEEDED'), pg_temp.fixture_id('hook'));
INSERT INTO run_purge_audit (id, actor, included_benchmark_runs, run_uuids_json, purged_at)
VALUES (pg_temp.fixture_id('purge-audit'), 'migration-test', true, '[]', now());
INSERT INTO run_repositories (id, run_id, alias, repo_url, target_branch, work_branch, created_at, updated_at)
VALUES (pg_temp.fixture_id('run-repository'), pg_temp.fixture_id('run-WAITING_GATE'), 'code',
        'https://scm.invalid/fixture/code.git', 'main', 'work', now(), now());
INSERT INTO run_workspace_cleanup_log (id, cleaned_at, run_id, run_status, size_bytes, reason, triggered_by)
VALUES (pg_temp.fixture_id('cleanup-log'), now(), pg_temp.fixture_id('run-SUCCEEDED'), 'SUCCEEDED', 1024, 'MANUAL', 'migration-test');
INSERT INTO server_metric_samples (id, captured_at, mem_used_bytes, mem_total_bytes)
VALUES (pg_temp.fixture_id('metric'), now(), 1024, 4096);
