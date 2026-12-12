-- Read-only preflight for PostgreSQL 16. Run on a copy before upgrading.
-- Only category names, counts and Run IDs are emitted.
WITH bindings AS (
    SELECT run_id, count(*) AS binding_count,
           array_agg(alias ORDER BY selection_order, alias) AS aliases,
           bool_or(NULLIF(btrim(base_head_sha), '') IS NULL) AS has_empty_sha
    FROM run_repositories
    GROUP BY run_id
),
checkout AS (
    SELECT DISTINCT e.run_id, e.event_type, item->>'alias' AS alias, item->>'head' AS sha
    FROM audit_events e
    CROSS JOIN LATERAL jsonb_array_elements(
        CASE WHEN e.payload_json IS JSON OBJECT THEN
            CASE WHEN jsonb_typeof(e.payload_json::jsonb->'repositories') = 'array'
                 THEN e.payload_json::jsonb->'repositories' ELSE '[]'::jsonb END
        ELSE '[]'::jsonb END
    ) item
    WHERE e.event_type IN ('checkout_started', 'checkout_finished')
),
findings AS (
    SELECT id AS run_id, 'context_root_set' AS category
    FROM runs WHERE NULLIF(btrim(context_root_dir), '') IS NOT NULL
    UNION ALL
    SELECT id, 'gate_mode_' || gate_mode || '_skip_gates_' || skip_gates::text FROM runs
    UNION ALL
    SELECT r.id, 'binding_count_' || coalesce(b.binding_count, 0)
    FROM runs r LEFT JOIN bindings b ON b.run_id = r.id
    UNION ALL
    SELECT b.run_id, 'binding_alias_' || b.alias FROM run_repositories b
    UNION ALL
    SELECT id, 'workspace_cleared' FROM runs WHERE cleared_at IS NOT NULL
    UNION ALL
    SELECT id, 'awaiting_checkout' FROM runs WHERE status IN ('CREATED', 'QUEUED')
    UNION ALL
    SELECT r.id, 'no_legacy_or_binding_sha'
    FROM runs r
    WHERE NULLIF(btrim(r.base_head_sha), '') IS NULL AND NOT EXISTS (
        SELECT 1 FROM run_repositories b WHERE b.run_id = r.id AND NULLIF(btrim(b.base_head_sha), '') IS NOT NULL
    )
    UNION ALL
    SELECT run_id, 'alias_sha_empty' FROM bindings WHERE has_empty_sha
    UNION ALL
    SELECT DISTINCT c.run_id, 'checkout_alias_binding_missing'
    FROM checkout c
    WHERE c.alias IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM run_repositories b WHERE b.run_id = c.run_id AND b.alias = c.alias
    )
    UNION ALL
    SELECT DISTINCT c.run_id, 'checkout_sha_missing_or_different'
    FROM checkout c JOIN run_repositories b ON b.run_id = c.run_id AND b.alias = c.alias
    WHERE c.event_type = 'checkout_finished' AND c.sha IS NOT NULL AND c.sha IS DISTINCT FROM b.base_head_sha
    UNION ALL
    SELECT r.id, 'benchmark_alias_or_sha_missing_or_different'
    FROM runs r
    WHERE EXISTS (
        SELECT 1
        FROM benchmark_run_cases c JOIN benchmark_runs benchmark ON benchmark.id = c.benchmark_run_id
        CROSS JOIN LATERAL jsonb_array_elements_text(benchmark.config_json::jsonb->'repository_aliases') expected(alias)
        LEFT JOIN run_repositories b ON b.run_id = r.id AND b.alias = expected.alias
        WHERE c.candidate_run_id = r.id
          AND (b.id IS NULL OR b.base_head_sha IS DISTINCT FROM
               c.source_manifest_json::jsonb->'repositories'->expected.alias->>'base_sha')
    )
    UNION ALL
    SELECT r.id, 'legacy_sha_without_first_binding_match'
    FROM runs r LEFT JOIN bindings b ON b.run_id = r.id
    LEFT JOIN run_repositories first_binding ON first_binding.run_id = r.id AND first_binding.alias = b.aliases[1]
    WHERE NULLIF(btrim(r.base_head_sha), '') IS NOT NULL
      AND r.base_head_sha IS DISTINCT FROM first_binding.base_head_sha
    UNION ALL
    SELECT r.id, 'launch_alias_binding_missing'
    FROM runs r
    WHERE EXISTS (
        SELECT 1
        FROM jsonb_array_elements_text(
            CASE WHEN r.launch_params_json IS JSON OBJECT THEN
                CASE WHEN jsonb_typeof(r.launch_params_json::jsonb->'repository_aliases') = 'array'
                     THEN r.launch_params_json::jsonb->'repository_aliases' ELSE '[]'::jsonb END
            ELSE '[]'::jsonb END
        ) expected(alias)
        WHERE NOT EXISTS (
            SELECT 1 FROM run_repositories b WHERE b.run_id = r.id AND b.alias = expected.alias
        )
    )
)
SELECT category, count(*) AS run_count, array_agg(run_id ORDER BY run_id) AS run_ids
FROM findings
GROUP BY category
ORDER BY category;
