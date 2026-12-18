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
GRANT USAGE ON SCHEMA public TO hgsdlc_worker;

-- Worker-owned execution, scheduling, and retention records.
GRANT SELECT, INSERT, UPDATE, DELETE ON
  agent_model_catalog, artifact_versions, assistant_chat_messages, assistant_conversations,
  assistant_proposals, audit_events, benchmark_case_evidence, benchmark_comparison_snapshots,
  benchmark_evaluations, benchmark_process_metrics, benchmark_recommendations,
  benchmark_run_cases, benchmark_runs, benchmark_user_decisions, debug_continuations,
  external_adapter_config, external_gate_callback, external_gate_exchange, external_gate_execution,
  external_gate_secrets, failure_snapshot_operations, gate_conversation_link,
  gate_instances, gate_review_comments, gate_review_cycles, gate_review_replies, gate_review_slots,
  idempotency_keys, node_executions, notification_deliveries, outbound_hook_record, run_external_gate_binding, run_input_files, run_outbound_hook, run_repositories, run_read_revisions,
  run_schedules, run_workspace_cleanup_log, runs, tags,
  worker_metric_samples, workspace_cleanup_jobs
TO hgsdlc_worker;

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
  WHERE session.token = worker_token AND session.expires_at >= statement_timestamp()
$$;
REVOKE ALL ON FUNCTION public.hgsdlc_worker_session_user(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.hgsdlc_worker_session_user(text) TO hgsdlc_worker;

-- Addressed scheduler receivers update an admitted invocation, while only API owns the engine and delivery history.
GRANT SELECT ON scheduler_job_executions, scheduler_delivery_attempts TO hgsdlc_worker;
GRANT UPDATE (state, attempt_generation, started_at, last_heartbeat_at, lease_expires_at,
  finished_at, result_code, result_summary) ON scheduler_job_executions TO hgsdlc_worker;

GRANT SELECT ON run_workers TO hgsdlc_worker;
GRANT INSERT (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at, capacity,
  workspace_root, execution_profile_key, workspace_binding_id) ON run_workers TO hgsdlc_worker;
GRANT UPDATE (incarnation_id, endpoint_uri, state, last_heartbeat_at, capacity, execution_profile_key,
  settings_applied_revision, settings_apply_json, schedule_leader, recovery_problem_json,
  operator_shutdown_requested_at, operator_shutdown_requested_by, operator_shutdown_completed_at,
  platform_shutdown_started_at) ON run_workers TO hgsdlc_worker;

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
  IF has_column_privilege('hgsdlc_worker', 'public.run_workers', 'recovery_confirmations_json', 'INSERT, UPDATE')
    OR has_table_privilege('hgsdlc_worker', 'public.run_workers', 'DELETE, TRUNCATE')
    OR has_column_privilege('hgsdlc_worker', 'public.sessions', 'token', 'SELECT')
    OR has_table_privilege('hgsdlc_worker', 'public.sessions', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.users', 'INSERT, UPDATE, DELETE, TRUNCATE')
    OR has_table_privilege('hgsdlc_worker', 'public.user_roles', 'INSERT, UPDATE, DELETE, TRUNCATE') THEN
    RAISE EXCEPTION 'Worker role must be unable to issue operator confirmations';
  END IF;
END
$$;

COMMIT;
