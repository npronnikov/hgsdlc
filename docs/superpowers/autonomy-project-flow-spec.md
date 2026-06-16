# Project Autonomy Page Spec

## Goal

Build `/autonomy` as a project-level analytics page with breakdown by `flow_canonical_name`.

The page should show:

- how autonomous the project's flows are structurally
- how much human wait time they create in practice
- how often rework is requested
- how metrics change compared with the previous equal period

Primary comparison mode:

- `last 30 days` vs `previous 30 days`

The same approach should support `7d`, `30d`, `90d`.

## Scope

The analytics are calculated:

- per project
- grouped by `flow_canonical_name`
- only for production runs
- excluding unfinished runs from actual traversal / wait / rework calculations

Branch does not matter. All project runs are aggregated together.

If the same conceptual flow changed canonical name, it is treated as a different row.

## Data Sources

### Runtime run data

Use `runs`:

- `project_id`
- `flow_canonical_name`
- `flow_snapshot_json`
- `status`
- `created_at`
- `debug_mode`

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

### Include only production runs

Include only runs where:

- `debug_mode = false`
- `flow_canonical_name` is not benchmark flow

Benchmark rule:

- exclude flows where `flow_canonical_name like 'benchmark:%'`

### Period filter

For selected period:

- current period = `[now - N days, now)`
- previous period = `[now - 2N days, now - N days)`

Example for 30d:

- current = last 30 days
- previous = 30 days before current period

### Successful run filter for actual metrics

Actual traversal, wait, and rework metrics are calculated only for runs with:

- `status = COMPLETED`

Unfinished and unsuccessful runs are excluded from:

- actual gate traversal counts
- gate wait time
- rework counts

They may still be excluded from the dataset entirely if the page is defined only around successful production execution. Current recommendation: use successful completed production runs only for all analytics shown on this page.

## Metric Model

The page has two metric families:

1. `Structural`
2. `Actual in period`

These must not be mixed.

## Structural Metrics

Structural metrics come from `flow_snapshot_json` stored on each run.

This is intentional: the page should reflect the flow version that actually ran, not the currently published version.

### Snapshot parsing

For every run, parse `flow_snapshot_json` and extract:

- `total_nodes`
- `input_gate_count_structural`
- `approval_gate_count_structural`

Definitions:

- `total_nodes`: total count of nodes in the flow snapshot
- `input_gate_count_structural`: count of nodes containing `HUMAN_INPUT` gates
- `approval_gate_count_structural`: count of nodes containing `HUMAN_APPROVAL` gates

If a node contains multiple human gates of different kinds, count them by kind.

If a node has no human gate, it contributes only to `total_nodes`.

### Structural autonomy index

For a single run:

`structural_autonomy_index = 1 - (input_gate_count_structural + approval_gate_count_structural) / total_nodes`

Presentation:

- store internally as decimal if convenient
- return to UI as percentage, rounded

Example:

- `10 nodes`
- `2 input gates`
- `1 approval gate`
- index = `1 - 3/10 = 0.70 = 70%`

### Aggregation of structural metrics per flow row

Rows are grouped by `flow_canonical_name`.

Inside one row, multiple run snapshots may exist in the selected period.

Per row calculate:

- `structural_nodes_avg`
- `structural_input_gates_avg`
- `structural_approval_gates_avg`
- `structural_autonomy_index_avg`

Recommended aggregation:

- average across successful runs in the period

Rationale:

- if the flow structure changed during the period, the row should reflect what actually ran during that period

### Aggregation of structural metrics at project level

Project-level structural autonomy should be weighted by successful run volume.

Definition:

- compute structural autonomy per successful run from its snapshot
- average across all successful runs in the project for the period

This yields:

- `project_structural_autonomy_index_weighted`

## Actual Metrics

Actual metrics are derived from `gate_instances` of successful runs only.

### Actual traversal rules

Each gate instance counts as one actual traversal.

If the same logical gate is reopened later:

- count it again

This is required behavior.

Repeated openings of the same `node_id` are separate actual traversals.

### Actual gate counts per run

For each successful run calculate:

- `actual_input_gate_instances`
- `actual_approval_gate_instances`

Definitions:

- `actual_input_gate_instances`: number of `gate_instances` with `gate_kind = HUMAN_INPUT`
- `actual_approval_gate_instances`: number of `gate_instances` with `gate_kind = HUMAN_APPROVAL`

### Averages per successful run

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

- gate belongs to a successful run
- `opened_at` is present
- `closed_at` is present

Unfinished runs are excluded entirely, so open gates from unfinished runs are ignored.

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

Only successful runs are considered for this page, so rework from unsuccessful or unfinished runs is excluded.

## Dataset Definitions

### Current period dataset

Successful production runs for the selected project where:

- created within current period
- `status = COMPLETED`
- `debug_mode = false`
- `flow_canonical_name not like 'benchmark:%'`

### Previous period dataset

Successful production runs for the selected project where:

- created within previous period
- `status = COMPLETED`
- `debug_mode = false`
- `flow_canonical_name not like 'benchmark:%'`

## Page Output Structure

The page should have:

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

## Flow Table

One row per `flow_canonical_name`.

Recommended columns:

### Flow identity

- `flow_canonical_name`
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

### Missing previous data

If previous period has no successful runs for the flow:

- delta absolute values may still be computed from zero
- percent change should be nullable or displayed as `new`

Do not fabricate misleading percentages.

## DTO Requirements

Because only successful completed production runs are included, the DTO must be explicit about dataset size.

At project level include:

- `successful_runs_current`
- `successful_runs_previous`

At flow row level include:

- `successful_runs_current`
- `successful_runs_previous`

This is required so consumers understand the denominator for all averages.

## Recommended API

`GET /api/projects/{projectId}/autonomy?period=30d`

Supported period values:

- `7d`
- `30d`
- `90d`

## Recommended Response Shape

```json
{
  "project_id": "uuid",
  "period": {
    "key": "30d",
    "label": "Last 30 days",
    "current_from": "2026-05-09T00:00:00Z",
    "current_to": "2026-06-08T00:00:00Z",
    "previous_from": "2026-04-09T00:00:00Z",
    "previous_to": "2026-05-09T00:00:00Z"
  },
  "summary": {
    "successful_runs_current": 0,
    "successful_runs_previous": 0,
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
      "successful_runs_current": 0,
      "successful_runs_previous": 0,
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

1. select successful production runs for current period and previous period
2. group by `flow_canonical_name`
3. parse `flow_snapshot_json` for structural metrics
4. join / lookup `gate_instances` by `run_id`
5. aggregate actual counts, wait time, and rework
6. build project summary from row aggregates

## Performance Expectation

Expected scale:

- about `300-400` runs per month per project
- about `50-60` projects total

This volume should be acceptable for query-time aggregation in PostgreSQL + application-layer snapshot parsing, assuming reasonable indexing.

Recommended indexes to confirm:

- `runs(project_id, created_at)`
- `runs(project_id, flow_canonical_name, created_at)`
- `runs(status, created_at)` if reused elsewhere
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
- rows are grouped by `flow_canonical_name`
- structural metrics come from stored run snapshot
- actual gate counts count every gate instance, including repeated reopenings
- wait metrics are split into input vs approval
- rework count equals count of `REWORK_REQUESTED` gate instances
- current period is compared against previous equal period
- project summary is derived from the same filtered dataset as the table
