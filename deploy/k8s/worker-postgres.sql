BEGIN;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'hgsdlc_worker') THEN
    CREATE ROLE hgsdlc_worker;
  END IF;
  IF EXISTS (
    SELECT 1 FROM pg_auth_members WHERE member = 'hgsdlc_worker'::regrole
  ) THEN
    RAISE EXCEPTION 'hgsdlc_worker must have no role memberships';
  END IF;
END
$$;

ALTER ROLE hgsdlc_worker WITH LOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE
  NOREPLICATION NOBYPASSRLS PASSWORD :'worker_password';

SET LOCAL search_path = public, pg_catalog;
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM hgsdlc_worker;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM hgsdlc_worker;
REVOKE CREATE ON SCHEMA public FROM hgsdlc_worker;
GRANT USAGE ON SCHEMA public TO hgsdlc_worker;

-- Execution transactions and owner-local cleanup. Business row mutation remains fenced by
-- worker_id, incarnation, work version and the accepted command/attempt in the application.
GRANT SELECT, INSERT, UPDATE ON
  artifact_versions, assistant_agent_sessions, assistant_chat_messages, assistant_context_turns,
  assistant_conversations, assistant_proposals,
  debug_continuations, external_gate_callback, external_gate_execution,
  failure_snapshot_operations, gate_instances, gate_review_comments, gate_review_cycles,
  gate_review_replies, gate_review_slots, idempotency_keys, node_executions, run_repositories
TO hgsdlc_worker;
-- The Gate exchange journal prunes its bounded per-execution history; Gate chat bindings
-- and owner workspace cleanup jobs can be removed after successful processing.
GRANT SELECT, INSERT, UPDATE, DELETE ON external_gate_exchange, gate_conversation_link TO hgsdlc_worker;
GRANT SELECT, INSERT, DELETE ON workspace_cleanup_jobs, run_workspace_cleanup_log TO hgsdlc_worker;
GRANT UPDATE (last_error) ON workspace_cleanup_jobs TO hgsdlc_worker;

-- Append-only history or immutable launch/evidence rows. Destructive Run/Benchmark purge is API-owned.
GRANT SELECT, INSERT ON audit_events, benchmark_case_evidence, benchmark_process_metrics,
  outbound_hook_record, run_external_gate_binding, run_input_files, worker_metric_samples TO hgsdlc_worker;
GRANT SELECT, INSERT ON run_read_revisions TO hgsdlc_worker;
GRANT UPDATE (project_id, revision, read_state_json) ON run_read_revisions TO hgsdlc_worker;

-- A Worker may create an assigned benchmark candidate and update the execution's mutable ORM fields.
-- Rebinding the permanent owner and changing immutable launch fields are not Worker operations.
GRANT SELECT, INSERT ON runs TO hgsdlc_worker;
GRANT UPDATE (project_id, flow_snapshot_json, catalog_snapshot_json, debug_flow_baseline_json,
  debug_continuation_epoch, debug_new_session_pending, model_resolution_json, checkpoint_mode,
  mcp_snapshot_json, launch_source, ai_session_mode, run_session_id, acp_process_status,
  acp_process_started_at, acp_process_last_seen_at, acp_process_command, acp_process_pid,
  publish_mode, work_branch, publish_status, publish_error_step, status, external_gate_retry_reserved_at,
  queued_reason, queued_gate_id, queued_at, current_node_id, launch_params_json, context_file_manifest_json,
  workspace_root, schedule_id, scheduled_for, error_code, error_message, token_usage_json, debug_mode,
  gate_mode, created_at, started_at, finished_at, cleared_at, benchmark_protected, resource_version,
  pending_gate_id) ON runs TO hgsdlc_worker;

-- API owns calendar definitions, but the latest Run's transition updates the calendar status.
GRANT SELECT ON run_schedules TO hgsdlc_worker;
GRANT UPDATE (last_run_status, updated_at) ON run_schedules TO hgsdlc_worker;

-- API owns definitions, case placement, report publication and recommendation decisions.
-- Owner handlers claim existing cases, admit candidates, collect evidence, execute Judge and finish the parent.
GRANT SELECT ON benchmark_runs, benchmark_run_cases, benchmark_comparison_snapshots,
  benchmark_recommendations, benchmark_user_decisions TO hgsdlc_worker;
GRANT UPDATE (status, finished_at, resource_version, catalog_snapshot_json) ON benchmark_runs TO hgsdlc_worker;
GRANT UPDATE (status, candidate_status, candidate_run_id, candidate_run_uuid, dispatch_token,
  dispatch_lease_until, resource_version, error_code, error_message, started_at, finished_at,
  assistance_gate_id, health_reason, health_checked_at, availability_status, judge_status)
  ON benchmark_run_cases TO hgsdlc_worker;
GRANT SELECT, INSERT ON benchmark_evaluations TO hgsdlc_worker;
GRANT UPDATE (status, raw_response, reference_result_json, challenger_result_json,
  validation_errors_json, finished_at) ON benchmark_evaluations TO hgsdlc_worker;

-- Owner discovery publishes a snapshot for the execution profile. Only API authors integrations.
GRANT SELECT, INSERT ON agent_model_catalog TO hgsdlc_worker;
GRANT UPDATE (catalog_revision, configuration_revision, refresh_json, snapshot_json)
  ON agent_model_catalog TO hgsdlc_worker;
GRANT SELECT ON external_adapter_config, secret_store_entries, run_outbound_hook, tags TO hgsdlc_worker;
-- PostgreSQL requires UPDATE on one column for the runtime's adapter row lock.
GRANT UPDATE (updated_at) ON external_adapter_config TO hgsdlc_worker;

-- Notifications are queued in the same Run transition transaction; the immediate path also accepts
-- and completes the durable delivery. Scheduler recovery runs in the Control Plane.
GRANT SELECT, INSERT, DELETE ON notification_deliveries TO hgsdlc_worker;
GRANT UPDATE (next_attempt_at, attempt_count, lease_token, lease_until, pause_reason, paused_at) ON notification_deliveries TO hgsdlc_worker;

GRANT SELECT ON flows, publication_approvals, publication_jobs, publication_requests, skill_files,
  skills, subagents, catalog_operation_lease TO hgsdlc_worker;
GRANT UPDATE (catalog_key) ON catalog_operation_lease TO hgsdlc_worker;
GRANT USAGE ON SEQUENCE audit_event_seq TO hgsdlc_worker;

GRANT SELECT ON api_key_allowed_projects, api_keys, benchmark_basket_cases, benchmark_baskets,
  benchmark_judge_configs, benchmarks, mcp_server_secrets, mcp_server_settings, outbound_hook,
  project_launch_profile, project_publication_templates, project_repositories, projects,
  scm_providers, system_settings, teams, user_identity_links, user_roles, users
TO hgsdlc_worker;

-- PostgreSQL requires UPDATE on one column for SELECT FOR SHARE on the settings revision.
GRANT UPDATE (updated_at) ON system_settings TO hgsdlc_worker;

-- Benchmark dispatch locks the project row while checking whether the project is archived.
GRANT UPDATE (updated_at) ON projects TO hgsdlc_worker;

-- Retention checks session expiry without seeing the bearer token.
GRANT SELECT (id, expires_at) ON sessions TO hgsdlc_worker;
CREATE OR REPLACE FUNCTION public.hgsdlc_worker_session_user(worker_token text)
RETURNS uuid
LANGUAGE sql STABLE STRICT SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT session.user_id
  FROM public.sessions AS session
  WHERE session.token_hash = worker_token AND session.expires_at >= statement_timestamp()
$$;
REVOKE ALL ON FUNCTION public.hgsdlc_worker_session_user(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.hgsdlc_worker_session_user(text) TO hgsdlc_worker;

-- Addressed scheduler receivers update an admitted invocation, while only API owns the engine and delivery history.
GRANT SELECT ON scheduler_job_executions, scheduler_delivery_attempts TO hgsdlc_worker;
GRANT UPDATE (state, attempt_generation, started_at, last_heartbeat_at, lease_expires_at,
  finished_at, result_code, result_summary) ON scheduler_job_executions TO hgsdlc_worker;
-- Worker can inspect calendar WAKE receipts but may update only addressed invocations.
-- API runs as the table owner and owns global invocations and delivery history.
ALTER TABLE scheduler_job_executions ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS hgsdlc_worker_scheduler_select ON scheduler_job_executions;
CREATE POLICY hgsdlc_worker_scheduler_select ON scheduler_job_executions
  FOR SELECT TO hgsdlc_worker USING (true);
DROP POLICY IF EXISTS hgsdlc_worker_scheduler_update ON scheduler_job_executions;
CREATE POLICY hgsdlc_worker_scheduler_update ON scheduler_job_executions
  FOR UPDATE TO hgsdlc_worker USING (target_kind = 'WORKER') WITH CHECK (target_kind = 'WORKER');

GRANT SELECT ON run_workers TO hgsdlc_worker;
GRANT INSERT (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at, capacity,
  workspace_root, execution_profile_key, workspace_binding_id) ON run_workers TO hgsdlc_worker;
GRANT UPDATE (incarnation_id, endpoint_uri, state, last_heartbeat_at, capacity, execution_profile_key,
  settings_applied_revision, settings_apply_json, recovery_problem_json,
  operator_shutdown_requested_at, operator_shutdown_requested_by, operator_shutdown_completed_at,
  platform_shutdown_started_at) ON run_workers TO hgsdlc_worker;
-- Revoke the historical column grant even when the script is applied to an upgraded role.
REVOKE UPDATE (schedule_leader) ON run_workers FROM hgsdlc_worker;

DO $$
BEGIN
  IF NOT has_column_privilege('hgsdlc_worker', 'public.system_settings', 'updated_at', 'UPDATE')
    OR has_column_privilege('hgsdlc_worker', 'public.system_settings', 'setting_key', 'UPDATE')
    OR has_column_privilege('hgsdlc_worker', 'public.system_settings', 'setting_value', 'UPDATE') THEN
    RAISE EXCEPTION 'Worker role must be able to lock settings without changing their keys or values';
  END IF;
  IF NOT has_column_privilege('hgsdlc_worker', 'public.projects', 'updated_at', 'UPDATE') OR EXISTS (
    SELECT 1 FROM pg_attribute
    WHERE attrelid = 'public.projects'::regclass AND attnum > 0 AND NOT attisdropped AND attname <> 'updated_at'
      AND has_column_privilege('hgsdlc_worker', 'public.projects', attnum, 'UPDATE')
  ) THEN
    RAISE EXCEPTION 'Worker role must have UPDATE on projects.updated_at only';
  END IF;
  IF has_schema_privilege('hgsdlc_worker', 'public', 'CREATE')
    OR has_column_privilege('hgsdlc_worker', 'public.run_workers', 'schedule_leader', 'UPDATE')
    OR has_column_privilege('hgsdlc_worker', 'public.runs', 'worker_id', 'UPDATE')
    OR has_table_privilege('hgsdlc_worker', 'public.runs', 'DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.assistant_agent_sessions', 'DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.assistant_context_turns', 'DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.run_schedules', 'INSERT, DELETE, TRUNCATE')
    OR has_column_privilege('hgsdlc_worker', 'public.run_schedules', 'next_fire_at', 'UPDATE')
    OR has_column_privilege('hgsdlc_worker', 'public.run_schedules', 'pending_fire_at', 'UPDATE')
    OR has_table_privilege('hgsdlc_worker', 'public.worker_metric_samples', 'UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.benchmark_comparison_snapshots', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.benchmark_recommendations', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.benchmark_user_decisions', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.benchmark_runs', 'INSERT, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.benchmark_run_cases', 'INSERT, DELETE, TRUNCATE')
    OR has_column_privilege('hgsdlc_worker', 'public.benchmark_run_cases', 'worker_id', 'UPDATE')
    OR has_table_privilege('hgsdlc_worker', 'public.external_adapter_config', 'INSERT, DELETE, TRUNCATE')
    OR has_column_privilege('hgsdlc_worker', 'public.external_adapter_config', 'config_yaml', 'UPDATE')
    OR has_table_privilege('hgsdlc_worker', 'public.secret_store_entries', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_any_column_privilege('hgsdlc_worker', 'public.secret_store_entries', 'INSERT, UPDATE')
    OR has_table_privilege('hgsdlc_worker', 'public.tags', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.flows', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.skills', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.subagents', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.scheduled_tasks', 'SELECT, INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.scheduler_delivery_attempts', 'INSERT, UPDATE, DELETE, TRUNCATE') THEN
    RAISE EXCEPTION 'Worker role must be unable to mutate administrative, calendar, authoring, report or retention state';
  END IF;
  IF has_column_privilege('hgsdlc_worker', 'public.run_workers', 'recovery_confirmations_json', 'INSERT, UPDATE')
    OR has_table_privilege('hgsdlc_worker', 'public.run_workers', 'DELETE, TRUNCATE')
    OR has_column_privilege('hgsdlc_worker', 'public.sessions', 'token_hash', 'SELECT')
    OR has_table_privilege('hgsdlc_worker', 'public.sessions', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.users', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.user_roles', 'INSERT, UPDATE, DELETE, TRUNCATE') THEN
    RAISE EXCEPTION 'Worker role must be unable to issue operator confirmations';
  END IF;
END
$$;

COMMIT;
