---
key: capabilities/benchmarks/benchmarking
title: Comparative testing
group: Quality evaluation
order: 30
status: experimental
last_updated: 2026-11-11
id: BEN-001
domain: benchmarks
---

# Comparative testing

A benchmark is a saved comparison configuration: a reference Flow, a challenger Flow, a basket of source Runs, a gate mode, and Final Judge settings. You can launch the same benchmark more than once. Each run has its own cases, candidate Runs, evaluations, and report.

## Access

The `/benchmark` section is available to users with the `ADMIN` or `FLOW_CONFIGURATOR` role and access to the project.

## Create and launch

1. Open `/benchmark/new`, then select a project, a published Reference Flow, and a published Challenger Flow or its draft.
2. Add completed production Runs of the reference Flow to the basket. Their workspaces must be available.
3. Configure gates and the Final Judge. **Save** creates the benchmark without launching a run.
4. On the benchmark page, select **Launch**. Select **Run again** for another full run.
5. Open a run from the benchmark's history to inspect case progress, evaluations, and the summary.

Editing benchmark settings affects only future runs. Launch freezes the configuration and basket contents and checks the source Runs again. If their workspaces changed or were cleaned up, the launch is rejected without creating a run.

A saved benchmark can exist without any runs. A run moves from `RUNNING` to `COMPLETED` after all cases reach a terminal state. `COMPLETED` does not mean that every case succeeded; inspect individual cases for errors. If a Final Judge evaluation fails, you can retry that case's evaluation without rerunning all cases.

## Evaluation and management

The Final Judge compares both results against the same task; only the challenger receives a verdict. You can select a model, Skills, and Subagents, and extend the instruction and result schema. Case details show evaluations, process metrics, token usage, and judge logs. Re-evaluation retains history and requires the source Runs and evidence to remain available.

The summary shows the share of valid comparisons. It does not select a winner while any case lacks a valid comparison; a challenger `FAIL` in any case keeps the reference recommendation. The user's decision is recorded separately.

You can cancel an active case or delete a finished run. A benchmark with active runs cannot be deleted. Source and candidate Runs remain protected from automatic retention purge. Operators must explicitly include protected Runs in a manual purge after reviewing the preview.

If the Challenger is a draft, do not edit or delete it until the run finishes: each candidate Run reads the current draft when created. Use a published version for repeatable comparisons.

## Routes

- Benchmark registry: `/benchmark`
- Create: `/benchmark/new`
- Settings and run history: `/benchmark/{benchmarkId}`
- Individual run report: `/benchmark/runs/{runId}`

## Further reading

- [Detailed benchmark guide](../../../../user-guide/benchmarks/benchmark-runs.md) (Russian)
- [Upgrade from 2.3.2 to 2.4.0](../../../../releases/upgrade-2.3.2-to-2.4.0.md) (Russian)

- [Launching a Flow](../execution/run-launch.md)
- [Run Console and audit](../observability/run-observability.md)
