# Project Autonomy Page Spec

## Goal

Use the existing `#/autonomy` design as the autonomy analytics entry point.

When the user clicks a project in that view, show project-level autonomy details with breakdown by `flow_canonical_name`.

The details view should show:

- how autonomous the project's flows are structurally
- how much human wait time they create in practice
- how often rework is requested
- how many successful runs completed with gates bypassed
- how metrics change compared with the previous equal period

Primary comparison mode:

- `last 30 days` vs `previous 30 days`

The same approach should support `7d`, `30d`, `90d`.

## Scope

The analytics are calculated:

- per project
- grouped by `flow_canonical_name`
- only for completed production runs

Branch does not matter. All project runs are aggregated together.

If the same conceptual flow changed canonical name, it is treated as a different row.

## Data Sources

### Runtime run data

Use `runs`:

- `project_id`
- `flow_canonical_name`
- `flow_snapshot_json`
- `status`
- `debug_mode`
- `skip_gates`
- `gate_mode`
- `finished_at`

Source: [RunEntity.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java)

### Runtime gate data

Use `gate_instances`:

- `run_id`
- `node_id`
- `gate_kind`
- `status`
- `opened_at`
- `closed_at`

Source: [GateInstanceEntity.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/domain/execution/GateInstanceEntity.java)

### Status enums

Use:

- `RunStatus.COMPLETED` as successful run
- `GateKind.HUMAN_INPUT`
- `GateKind.HUMAN_APPROVAL`
- `GateStatus.REWORK_REQUESTED`

Sources:

- [RunStatus.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/domain/execution/RunStatus.java)
- [GateKind.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/domain/execution/GateKind.java)
- [GateStatus.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/domain/execution/GateStatus.java)

## Filtering Rules

### Included dataset

All metrics on this page are calculated from one dataset only.

Include only runs where:

- `status = COMPLETED`
- `debug_mode = false`
- `flow_canonical_name not like 'benchmark:%'`
- `finished_at` is not null

This rule applies to:

- structural metrics
- actual traversal metrics
- gate wait metrics
- rework metrics
- summary cards
- flow table
- deltas

### Gates bypass diagnostic

Runs with gates bypassed remain in the dataset.

They must not be excluded from the page.

Instead, expose them explicitly as a diagnostic counter.

Definition:

- a run is considered `gates_bypassed` when `skip_gates = true` or `gate_mode != REQUIRE_ALL_GATES`

This counter exists to explain why a flow may be structurally human-dependent while showing reduced actual gate activity.

### Period filter

Use UTC day buckets, not rolling `now - N days`.

For selected period:

- let `utc_today_start` be today's `00:00:00Z`
- current period = `[utc_today_start - N days, utc_today_start)`
- previous period = `[utc_today_start - 2N days, utc_today_start - N days)`

Use `finished_at` as the time axis for period membership.

Example for `30d` when `utc_today_start = 2026-06-16T00:00:00Z`:

- current = `[2026-05-17T00:00:00Z, 2026-06-16T00:00:00Z)`
- previous = `[2026-04-17T00:00:00Z, 2026-05-17T00:00:00Z)`

## Metric Model

The page has two metric families:

1. `Structural`
2. `Actual in period`

These must not be mixed.

### Structural meaning

Structural metrics describe what the flow required by design at the time the run was executed.

Source:

- `flow_snapshot_json` stored on the run

Interpretation:

- how many nodes existed in the executed snapshot
- how many of those nodes were human-input nodes
- how many of those nodes were human-approval nodes
- how autonomous the executed flow design was

### Actual meaning

Actual metrics describe what really happened in successful completed runs during the selected period.

Source:

- `gate_instances` of runs in the filtered dataset

Interpretation:

- how many gate traversals actually happened
- how long gates actually waited
- how often rework was actually requested

## Structural Metrics

Structural metrics come from `flow_snapshot_json` stored on each run.

This is intentional: the page should reflect the flow version that actually ran, not the currently published version.

### Snapshot parsing

For every run, parse `flow_snapshot_json` and extract:

- `total_nodes`
- `input_gate_count_structural`
- `approval_gate_count_structural`

Definitions based on the current snapshot model:

- `total_nodes`: total count of nodes in the flow snapshot
- `input_gate_count_structural`: count of nodes representing `human_input`
- `approval_gate_count_structural`: count of nodes representing `human_approval`

Because the current flow model represents human gates as dedicated nodes, count structural human gates by node type in the snapshot.

Implementation rule:

- resolve node kind from snapshot fields used by the current model, such as `type`, `node_kind`, or `gate_kind`, according to the serialized snapshot shape

If a node is not a human node, it contributes only to `total_nodes`.

### Structural autonomy index

For a single run:

`structural_autonomy_index = 1 - (input_gate_count_structural + approval_gate_count_structural) / total_nodes`

Presentation:

- store internally as decimal if convenient
- return to UI as percentage, rounded

Example:

- `10 nodes`
- `2 input gate nodes`
- `1 approval gate node`
- index = `1 - 3/10 = 0.70 = 70%`

### Aggregation of structural metrics per flow row

Rows are grouped by `flow_canonical_name`.

Inside one row, multiple run snapshots may exist in the selected period.

Per row calculate:

- `structural_nodes_avg`
- `structural_input_gates_avg`
- `structural_approval_gates_avg`
- `structural_autonomy_index_avg`

Aggregation:

- average across runs in the current row dataset

Rationale:

- if the flow structure changed during the period, the row should reflect what actually ran during that period

### Aggregation of structural metrics at project level

Project-level structural autonomy should be weighted by successful run volume.

Definition:

- compute structural autonomy per run from its snapshot
- average across all runs in the project dataset for the period

This yields:

- `project_structural_autonomy_index_weighted`

## Actual Metrics

Actual metrics are derived from `gate_instances` of runs in the filtered dataset.

### Actual traversal rules

Each gate instance counts as one actual traversal.

If the same logical gate is reopened later:

- count it again

This is required behavior.

Repeated openings of the same `node_id` are separate actual traversals.

### Actual gate counts per run

For each run calculate:

- `actual_input_gate_instances`
- `actual_approval_gate_instances`

Definitions:

- `actual_input_gate_instances`: number of `gate_instances` with `gate_kind = HUMAN_INPUT`
- `actual_approval_gate_instances`: number of `gate_instances` with `gate_kind = HUMAN_APPROVAL`

### Averages per run

Per flow row calculate:

- `avg_input_gate_instances_per_successful_run`
- `avg_approval_gate_instances_per_successful_run`

Formulas:

- `avg_input_gate_instances_per_successful_run = total_input_gate_instances / successful_runs`
- `avg_approval_gate_instances_per_successful_run = total_approval_gate_instances / successful_runs`

Per project calculate the same metrics across all successful runs of the project.

## Gate Wait Time

Use explicit name:

- `gate wait time`

Do not call it human effort.

### Wait time definition

For one gate instance:

- `gate_wait_time = closed_at - opened_at`

Count gate wait only when:

- gate belongs to a run in the filtered dataset
- `opened_at` is present
- `closed_at` is present

### Wait time by gate type

Calculate separately:

- `input_gate_wait_minutes_total`
- `approval_gate_wait_minutes_total`

And averages:

- `avg_input_gate_wait_minutes_per_successful_run`
- `avg_approval_gate_wait_minutes_per_successful_run`

Optional derived metric for UI:

- `avg_total_gate_wait_minutes_per_successful_run`

Formula:

- `(input_gate_wait_minutes_total + approval_gate_wait_minutes_total) / successful_runs`

### Row-level aggregation

Per `flow_canonical_name` row calculate:

- total input gate wait minutes
- total approval gate wait minutes
- average input gate wait minutes per successful run
- average approval gate wait minutes per successful run

### Project-level aggregation

At project level calculate:

- total input gate wait minutes
- total approval gate wait minutes
- average input gate wait minutes per successful run
- average approval gate wait minutes per successful run

## Rework

Rework definition:

- every `gate_instances` record with `status = REWORK_REQUESTED`

This is the only rework counter for the page.

### Rework aggregation

Per flow row:

- `rework_requested_count`

Per project:

- `rework_requested_count`

## Dataset Definitions

### Current period dataset

Completed production runs for the selected project where:

- `finished_at` is within current period
- `status = COMPLETED`
- `debug_mode = false`
- `flow_canonical_name not like 'benchmark:%'`

### Previous period dataset

Completed production runs for the selected project where:

- `finished_at` is within previous period
- `status = COMPLETED`
- `debug_mode = false`
- `flow_canonical_name not like 'benchmark:%'`

## Page Output Structure

The autonomy experience should follow the existing `#/autonomy` design.

The project details opened from that view should have:

1. project summary cards
2. flow table
3. deltas vs previous equal period

## Summary Cards

Recommended project-level cards:

### 1. Weighted structural autonomy index

Value:

- weighted average structural autonomy across successful runs in current period

Delta:

- difference vs previous period in percentage points

### 2. Avg input gates per successful run

Value:

- average actual `HUMAN_INPUT` gate instances per successful run

Delta:

- difference vs previous period

### 3. Avg approval gates per successful run

Value:

- average actual `HUMAN_APPROVAL` gate instances per successful run

Delta:

- difference vs previous period

### 4. Avg input gate wait time per successful run

Value:

- average input gate wait minutes per successful run

Delta:

- difference vs previous period

### 5. Avg approval gate wait time per successful run

Value:

- average approval gate wait minutes per successful run

Delta:

- difference vs previous period

### 6. Total reworks

Value:

- total count of `REWORK_REQUESTED`

Delta:

- difference or percent change vs previous period

### 7. Successful flow runs

Value:

- count of successful production runs included in current period

Delta:

- difference or percent change vs previous period

### 8. Runs with gates bypassed

Value:

- count of successful runs in current period where gates were bypassed

Delta:

- difference or percent change vs previous period

This is a diagnostic transparency metric, not an autonomy metric.

## Flow Table

Use union row semantics.

One row per `flow_canonical_name` that appears in either:

- current period dataset
- previous period dataset

Add:

- `row_status = active | new | gone`

Definitions:

- `active`: flow exists in both current and previous period
- `new`: flow exists only in current period
- `gone`: flow exists only in previous period

Recommended columns:

### Flow identity

- `flow_canonical_name`
- `row_status`
- successful run count in current period

### Structural

- average node count
- average input gate count
- average approval gate count
- average structural autonomy index

### Actual traversal

- avg input gate instances per successful run
- avg approval gate instances per successful run

### Gate wait time

- avg input gate wait per successful run
- avg approval gate wait per successful run
- total input gate wait
- total approval gate wait

### Rework

- `rework_requested_count`

### Delta

Per row include deltas vs previous period for:

- structural autonomy index
- avg input gate instances per successful run
- avg approval gate instances per successful run
- avg input gate wait per successful run
- avg approval gate wait per successful run
- rework requested count
- successful runs

## Delta Rules

Use previous equal period.

### Delta types

Use:

- absolute delta for counts
- percentage-point delta for index/ratio/averages where appropriate
- optional percent delta for totals in UI secondary text

Recommended:

- autonomy index: `pp`
- gate instances per run: absolute
- wait minutes per run: absolute minutes
- reworks: absolute count and optional `%`
- successful runs: absolute count and optional `%`
- runs with gates bypassed: absolute count and optional `%`

### Missing previous data

If previous period has no successful runs for the flow:

- absolute delta values may still be computed from zero
- percent change should be nullable or displayed as `new`

If a row exists only in previous period:

- keep the row in the union result
- current-period metrics should use zero or null according to metric semantics
- row should be labeled `gone`

Do not fabricate misleading percentages.

## DTO Requirements

Because only successful completed production runs are included, the DTO must be explicit about dataset size.

At project level include:

- `successful_runs_current`
- `successful_runs_previous`
- `successful_runs_with_gates_bypassed_current`
- `successful_runs_with_gates_bypassed_previous`

At flow row level include:

- `successful_runs_current`
- `successful_runs_previous`
- `row_status`

This is required so consumers understand the denominator for all averages and the presence semantics of union rows.

## Recommended API

`GET /api/projects/{projectId}/autonomy?period=30d`

Supported period values:

- `7d`
- `30d`
- `90d`

## Frontend Integration Contract

The current `#/autonomy` implementation is only a mockup.

Phase 1 replaces mock data with real backend data and treats project autonomy as a project-scoped details page.

The intended navigation is:

1. user opens a project
2. user clicks the autonomy entry for that project
3. frontend opens the project autonomy page
4. page loads live analytics for that exact project

### Route contract

Recommended route shape:

- `#/projects/:projectId/autonomy`

If the frontend keeps hash routing, the concrete URL example is:

- `#/projects/7f6d7e4b-2aa8-4c60-8f4b-8f8e3d2a9c11/autonomy`

Phase 1 should not use a global autonomy page without project context.

The page must always be opened with a concrete `projectId` route parameter.

### Data loading contract

When `projectId` route param is present:

1. read selected period from page state
2. call `GET /api/projects/{projectId}/autonomy?period=<7d|30d|90d>`
3. render summary cards from `summary`
4. render flow table from `flows`
5. show comparison caption from `period`

The default selected period should remain:

- `30d`

The period switcher should re-query the backend and must not use client-side mock recomputation.

### Navigation source

The project page should expose an autonomy action that navigates to:

- `#/projects/:projectId/autonomy`

Phase 1 does not require a separate autonomy landing page, ranking page, or project picker inside autonomy itself.

### Page states

The frontend should support these explicit states:

- `loading`: cards and table render skeleton/loading placeholders
- `loaded`: normal analytics view
- `empty-data`: valid project, but `successful_runs_current = 0` and `successful_runs_previous = 0`
- `error`: request failed or backend returned validation/not-found error

Recommended error behaviors:

- `404`: project not found
- `400`: unsupported period
- other errors: generic fetch failure state with retry action

Recommended empty-data message:

- `No completed production runs for the selected period`

## Frontend Field Mapping

The current `#/autonomy` page can keep its overall structure, but the data source must switch from mock snapshot computation to the backend response.

### Header

Use:

- page title from existing static page title
- comparison caption from `period.current_from`, `period.current_to`, `period.previous_from`, `period.previous_to`
- period switcher from supported period keys: `7d`, `30d`, `90d`

### Summary cards

Recommended mapping:

1. `Weighted autonomy index`
   - value: `summary.weighted_structural_autonomy_index_pct`
   - delta: `summary.delta_weighted_structural_autonomy_index_pp`

2. `Avg input gates per successful run`
   - value: `summary.avg_input_gate_instances_per_successful_run`
   - delta: `summary.delta_avg_input_gate_instances_per_successful_run`

3. `Avg approval gates per successful run`
   - value: `summary.avg_approval_gate_instances_per_successful_run`
   - delta: `summary.delta_avg_approval_gate_instances_per_successful_run`

4. `Avg input gate wait per successful run`
   - value: `summary.avg_input_gate_wait_minutes_per_successful_run`
   - delta: `summary.delta_avg_input_gate_wait_minutes_per_successful_run`

5. `Avg approval gate wait per successful run`
   - value: `summary.avg_approval_gate_wait_minutes_per_successful_run`
   - delta: `summary.delta_avg_approval_gate_wait_minutes_per_successful_run`

6. `Reworks`
   - value: `summary.rework_requested_count`
   - delta: `summary.delta_rework_requested_count`

7. `Successful runs`
   - value: `summary.successful_runs_current`
   - delta: `summary.delta_successful_runs`

8. `Runs with gates bypassed`
   - value: `summary.successful_runs_with_gates_bypassed_current`
   - delta: `summary.delta_successful_runs_with_gates_bypassed`

### Flow table

One row per `flow_canonical_name` from the union dataset.

Recommended displayed columns:

- `flow_canonical_name`
- `row_status`
- `successful_runs_current`
- `structural.autonomy_index_pct_avg`
- `structural.nodes_avg`
- `structural.input_gates_avg`
- `structural.approval_gates_avg`
- `actual.avg_input_gate_instances_per_successful_run`
- `actual.avg_approval_gate_instances_per_successful_run`
- `wait_time.avg_input_gate_wait_minutes_per_successful_run`
- `wait_time.avg_approval_gate_wait_minutes_per_successful_run`
- `rework.rework_requested_count`

### Row-status presentation

UI semantics:

- `active`: neutral/default
- `new`: positive/informational badge
- `gone`: muted/warning badge

Do not filter out `gone` rows in the frontend.

## Recommended Response Shape

```json
{
  "project_id": "uuid",
  "period": {
    "key": "30d",
    "label": "Last 30 days",
    "timezone": "UTC",
    "bucket_mode": "day",
    "current_from": "2026-05-17T00:00:00Z",
    "current_to": "2026-06-16T00:00:00Z",
    "previous_from": "2026-04-17T00:00:00Z",
    "previous_to": "2026-05-17T00:00:00Z"
  },
  "summary": {
    "successful_runs_current": 0,
    "successful_runs_previous": 0,
    "delta_successful_runs": 0,
    "successful_runs_with_gates_bypassed_current": 0,
    "successful_runs_with_gates_bypassed_previous": 0,
    "delta_successful_runs_with_gates_bypassed": 0,
    "weighted_structural_autonomy_index_pct": 0,
    "delta_weighted_structural_autonomy_index_pp": 0,
    "avg_input_gate_instances_per_successful_run": 0,
    "delta_avg_input_gate_instances_per_successful_run": 0,
    "avg_approval_gate_instances_per_successful_run": 0,
    "delta_avg_approval_gate_instances_per_successful_run": 0,
    "avg_input_gate_wait_minutes_per_successful_run": 0,
    "delta_avg_input_gate_wait_minutes_per_successful_run": 0,
    "avg_approval_gate_wait_minutes_per_successful_run": 0,
    "delta_avg_approval_gate_wait_minutes_per_successful_run": 0,
    "input_gate_wait_minutes_total": 0,
    "approval_gate_wait_minutes_total": 0,
    "rework_requested_count": 0,
    "delta_rework_requested_count": 0
  },
  "flows": [
    {
      "flow_canonical_name": "string",
      "row_status": "active",
      "successful_runs_current": 0,
      "successful_runs_previous": 0,
      "delta_successful_runs": 0,
      "structural": {
        "nodes_avg": 0,
        "input_gates_avg": 0,
        "approval_gates_avg": 0,
        "autonomy_index_pct_avg": 0,
        "delta_autonomy_index_pp": 0
      },
      "actual": {
        "avg_input_gate_instances_per_successful_run": 0,
        "delta_avg_input_gate_instances_per_successful_run": 0,
        "avg_approval_gate_instances_per_successful_run": 0,
        "delta_avg_approval_gate_instances_per_successful_run": 0
      },
      "wait_time": {
        "input_gate_wait_minutes_total": 0,
        "approval_gate_wait_minutes_total": 0,
        "avg_input_gate_wait_minutes_per_successful_run": 0,
        "delta_avg_input_gate_wait_minutes_per_successful_run": 0,
        "avg_approval_gate_wait_minutes_per_successful_run": 0,
        "delta_avg_approval_gate_wait_minutes_per_successful_run": 0
      },
      "rework": {
        "rework_requested_count": 0,
        "delta_rework_requested_count": 0
      }
    }
  ]
}
```

## Query Strategy

Initial implementation does not require a separate physical read model.

Recommended approach:

1. select current-period runs by `project_id` and `finished_at`
2. select previous-period runs by `project_id` and `finished_at`
3. parse `flow_snapshot_json` for structural metrics
4. join or lookup `gate_instances` by `run_id`
5. aggregate actual counts, wait time, rework, and gates-bypassed diagnostics
6. build union flow rows from current and previous grouped results
7. build project summary from the same filtered datasets

## Performance Expectation

Expected scale:

- about `300-400` runs per month per project
- about `50-60` projects total

This volume should be acceptable for query-time aggregation in PostgreSQL + application-layer snapshot parsing, assuming reasonable indexing.

Recommended indexes to confirm:

- `runs(project_id, finished_at)`
- `runs(project_id, flow_canonical_name, finished_at)`
- `runs(status, finished_at)` if reused elsewhere
- `gate_instances(run_id)`
- optionally `gate_instances(run_id, gate_kind, status)`

## Non-Goals for Phase 1

Do not implement yet:

- separate materialized read model table
- branch-level slicing
- benchmark/debug analytics
- special treatment for incomplete runs
- snapshot denormalization cache

## Future Optimization Options

If query-time parsing becomes expensive later, consider:

- denormalizing structural metrics onto `runs`
- building daily rollups per `project_id + flow_canonical_name`
- materialized analytics table for dashboard reads

## Acceptance Criteria

The implementation is correct when:

- only completed production runs are included
- benchmark and debug runs are excluded
- period membership is based on `finished_at`
- period windows use UTC day buckets
- rows are grouped by `flow_canonical_name`
- flow rows use union semantics across current and previous periods
- structural metrics come from stored run snapshot
- structural human gate counts reflect the current human-node snapshot model
- actual gate counts count every gate instance, including repeated reopenings
- wait metrics are split into input vs approval
- rework count equals count of `REWORK_REQUESTED` gate instances
- runs with bypassed gates are exposed as a separate diagnostic counter
- project summary is derived from the same filtered dataset as the table
