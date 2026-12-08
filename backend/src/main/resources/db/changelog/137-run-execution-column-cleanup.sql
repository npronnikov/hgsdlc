--liquibase formatted sql

--changeset hgd:137-verify-and-transfer-run-base dbms:postgresql splitStatements:false
DO $cleanup$
DECLARE
    finding record;
BEGIN
    LOCK TABLE runs, run_repositories IN SHARE ROW EXCLUSIVE MODE;
    FOR finding IN
        WITH audit_documents AS (
            SELECT run_id, sequence_no, event_type,
                   CASE WHEN payload_json IS JSON OBJECT THEN payload_json::jsonb END AS payload
            FROM audit_events
            WHERE event_type IN ('checkout_started', 'checkout_finished')
        ),
        checkout_items AS (
            SELECT a.run_id, a.sequence_no, a.event_type, item->>'alias' AS alias,
                   item->>'status' AS status, item->>'head' AS sha, position
            FROM audit_documents a
            CROSS JOIN LATERAL jsonb_array_elements(
                CASE WHEN jsonb_typeof(a.payload->'repositories') = 'array'
                     THEN a.payload->'repositories' ELSE '[]'::jsonb END
            ) WITH ORDINALITY AS items(item, position)
        ),
        first_checkout AS (
            SELECT DISTINCT ON (run_id, alias) run_id, alias, sha
            FROM checkout_items
            WHERE event_type = 'checkout_finished' AND status = 'checked_out'
            ORDER BY run_id, alias, sequence_no
        ),
        checkout_order AS (
            SELECT DISTINCT ON (run_id) run_id, alias
            FROM checkout_items
            WHERE event_type = 'checkout_started' AND position = 1
            ORDER BY run_id, sequence_no
        ),
        launch_documents AS (
            SELECT id AS run_id,
                   CASE WHEN launch_params_json IS JSON OBJECT THEN launch_params_json::jsonb END AS payload
            FROM runs WHERE launch_params_json IS NOT NULL
        ),
        benchmark_documents AS (
            SELECT c.candidate_run_id AS run_id,
                   CASE WHEN b.config_json IS JSON OBJECT THEN b.config_json::jsonb END AS config,
                   CASE WHEN c.source_manifest_json IS JSON OBJECT THEN c.source_manifest_json::jsonb END AS manifest
            FROM benchmark_run_cases c
            JOIN benchmark_runs b ON b.id = c.benchmark_run_id
            WHERE c.candidate_run_id IS NOT NULL
        ),
        benchmark_aliases AS (
            SELECT b.run_id, alias, position, b.manifest->'repositories'->alias->>'base_sha' AS sha
            FROM benchmark_documents b
            CROSS JOIN LATERAL jsonb_array_elements_text(
                CASE WHEN jsonb_typeof(b.config->'repository_aliases') = 'array'
                     THEN b.config->'repository_aliases' ELSE '[]'::jsonb END
            ) WITH ORDINALITY AS item(alias, position)
        ),
        launch_aliases AS (
            SELECT l.run_id, alias
            FROM launch_documents l
            CROSS JOIN LATERAL jsonb_array_elements_text(
                CASE WHEN jsonb_typeof(l.payload->'repository_aliases') = 'array'
                     THEN l.payload->'repository_aliases' ELSE '[]'::jsonb END
            ) AS item(alias)
        ),
        required_aliases AS (
            SELECT run_id, alias FROM checkout_items
            UNION SELECT run_id, alias FROM launch_aliases
            UNION SELECT run_id, alias FROM benchmark_aliases
        ),
        first_binding AS (
            SELECT DISTINCT ON (run_id) run_id, alias
            FROM run_repositories
            ORDER BY run_id, selection_order, alias
        ),
        legacy_bases AS (
            SELECT r.id AS run_id, r.base_head_sha AS sha,
                   CASE WHEN r.launch_source = 'BENCHMARK' THEN benchmark.alias ELSE primary_binding.alias END AS alias,
                   CASE WHEN r.launch_source = 'BENCHMARK' THEN benchmark.sha ELSE checked.sha END AS evidence_sha,
                   r.launch_source = 'BENCHMARK' AS benchmark,
                   checkout_order.alias AS checkout_first_alias
            FROM runs r
            LEFT JOIN first_binding primary_binding ON primary_binding.run_id = r.id
            LEFT JOIN checkout_order ON checkout_order.run_id = r.id
            LEFT JOIN first_checkout checked ON checked.run_id = r.id AND checked.alias = primary_binding.alias
            LEFT JOIN benchmark_aliases benchmark ON benchmark.run_id = r.id AND benchmark.position = 1
            WHERE NULLIF(btrim(r.base_head_sha), '') IS NOT NULL
        ),
        transfers AS (
            SELECT l.run_id, b.id AS binding_id, l.sha
            FROM legacy_bases l
            JOIN run_repositories b ON b.run_id = l.run_id AND b.alias = l.alias
            WHERE b.base_head_sha IS NULL AND l.evidence_sha = l.sha
                AND (l.benchmark OR l.checkout_first_alias = l.alias)
        ),
        anomalies AS (
            SELECT id AS run_id, 'gate_mode_conflict' AS category
            FROM runs WHERE gate_mode = 'REQUIRE_ALL_GATES' AND skip_gates
            UNION ALL
            SELECT id, 'context_root_unverified' FROM runs
            WHERE NULLIF(btrim(context_root_dir), '') IS NOT NULL
              AND context_root_dir IS DISTINCT FROM rtrim(workspace_root, '/') || '/.hgsdlc/context'
            UNION ALL
            SELECT a.run_id, 'checkout_audit_invalid' FROM audit_documents a WHERE a.payload IS NULL
            UNION ALL
            SELECT l.run_id, 'launch_snapshot_invalid' FROM launch_documents l WHERE l.payload IS NULL
            UNION ALL
            SELECT b.run_id, 'benchmark_snapshot_invalid' FROM benchmark_documents b
            WHERE b.manifest IS NULL OR b.config IS NULL
              OR NOT EXISTS (SELECT 1 FROM benchmark_aliases item WHERE item.run_id = b.run_id)
            UNION ALL
            SELECT a.run_id, 'binding_missing' FROM required_aliases a
            WHERE NOT EXISTS (SELECT 1 FROM run_repositories b WHERE b.run_id = a.run_id AND b.alias = a.alias)
            UNION ALL
            SELECT l.run_id, 'legacy_sha_unattributed' FROM legacy_bases l
            WHERE (NOT l.benchmark AND l.checkout_first_alias IS NOT NULL AND l.checkout_first_alias IS DISTINCT FROM l.alias)
               OR (l.evidence_sha IS NOT NULL AND l.evidence_sha IS DISTINCT FROM l.sha)
               OR NOT EXISTS (
                    SELECT 1 FROM run_repositories b
                    WHERE b.run_id = l.run_id AND b.alias = l.alias AND b.base_head_sha = l.sha
                    UNION ALL SELECT 1 FROM transfers t WHERE t.run_id = l.run_id
               )
            UNION ALL
            SELECT c.run_id, 'checkout_sha_unverified' FROM first_checkout c
            JOIN run_repositories b ON b.run_id = c.run_id AND b.alias = c.alias
            WHERE (NULLIF(btrim(c.sha), '') IS NULL OR b.base_head_sha IS DISTINCT FROM c.sha)
              AND NOT EXISTS (SELECT 1 FROM transfers t WHERE t.binding_id = b.id AND t.sha = c.sha)
            UNION ALL
            SELECT a.run_id, 'benchmark_sha_unverified' FROM benchmark_aliases a
            JOIN run_repositories b ON b.run_id = a.run_id AND b.alias = a.alias
            WHERE (NULLIF(btrim(a.sha), '') IS NULL OR b.base_head_sha IS DISTINCT FROM a.sha)
              AND NOT EXISTS (SELECT 1 FROM transfers t WHERE t.binding_id = b.id AND t.sha = a.sha)
            UNION ALL
            SELECT b.run_id, 'started_run_alias_sha_missing'
            FROM run_repositories b
            WHERE NULLIF(btrim(b.base_head_sha), '') IS NULL
              AND EXISTS (SELECT 1 FROM node_executions n WHERE n.run_id = b.run_id)
              AND NOT EXISTS (SELECT 1 FROM transfers t WHERE t.binding_id = b.id)
        )
        SELECT run_id, category, NULL::uuid AS binding_id, NULL::text AS sha FROM anomalies
        UNION ALL
        SELECT run_id, NULL, binding_id, sha FROM transfers
        ORDER BY category NULLS LAST, run_id
    LOOP
        IF finding.category IS NOT NULL THEN
            RAISE EXCEPTION 'Run column cleanup blocked: % for Run %', finding.category, finding.run_id;
        END IF;
        UPDATE run_repositories SET base_head_sha = finding.sha
        WHERE id = finding.binding_id AND base_head_sha IS NULL;
    END LOOP;
END
$cleanup$;

--changeset hgd:137-drop-run-execution-columns
--preconditions onFail:HALT onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM runs WHERE gate_mode = 'REQUIRE_ALL_GATES' AND skip_gates
--precondition-sql-check expectedResult:0 SELECT count(*) FROM runs r WHERE NULLIF(TRIM(r.context_root_dir), '') IS NOT NULL AND r.context_root_dir IS DISTINCT FROM TRIM(TRAILING '/' FROM r.workspace_root) || '/.hgsdlc/context'
--precondition-sql-check expectedResult:0 SELECT count(*) FROM runs r WHERE NULLIF(TRIM(r.base_head_sha), '') IS NOT NULL AND NOT EXISTS (SELECT 1 FROM run_repositories b WHERE b.run_id = r.id AND b.base_head_sha = r.base_head_sha)
ALTER TABLE runs DROP COLUMN context_root_dir;
ALTER TABLE runs DROP COLUMN base_head_sha;
ALTER TABLE runs DROP COLUMN skip_gates;
