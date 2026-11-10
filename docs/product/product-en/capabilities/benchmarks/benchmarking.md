---
key: capabilities/benchmarks/benchmarking
title: Comparative testing
group: Quality evaluation
order: 30
status: experimental
last_updated: 2026-11-10
id: BEN-001
domain: benchmarks
---

# Comparative testing

A benchmark is a saved comparison configuration: a reference Flow, a challenger Flow, a basket of source Runs, a gate mode, and Final Judge settings. You can launch the same benchmark more than once. Each run has its own cases, candidate Runs, evaluations, and report.

## Access

The `/benchmark` section is available to users with the `ADMIN` or `FLOW_CONFIGURATOR` role and access to the project.

## Create and launch

1. Open `/benchmark/new`, then select a project and two published Flows.
2. Add completed production Runs of the reference Flow to the basket. Their workspaces must be available.
3. Configure gates and the Final Judge. **Save** creates the benchmark without launching a run.
4. On the benchmark page, select **Launch**. Select **Run again** for another full run.
5. Open a run from the benchmark's history to inspect case progress, evaluations, and the summary.

Editing benchmark settings affects only future runs. Launch freezes the configuration and basket contents and checks the source Runs again. If their workspaces changed or were cleaned up, the launch is rejected without creating a run.

A saved benchmark can exist without any runs. A run moves from `RUNNING` to `COMPLETED` after all cases reach a terminal state. `COMPLETED` does not mean that every case succeeded; inspect individual cases for errors. If a Final Judge evaluation fails, you can retry that case's evaluation without rerunning all cases.

## Routes

- Benchmark registry: `/benchmark`
- Create: `/benchmark/new`
- Settings and run history: `/benchmark/{benchmarkId}`
- Individual run report: `/benchmark/runs/{runId}`

## Further reading

- [Launching a Flow](../execution/run-launch.md)
- [Run Console and audit](../observability/run-observability.md)
