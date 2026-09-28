---
key: capabilities/benchmarks/benchmarking
title: Comparative testing (Benchmark)
group: Evaluation
order: 30
status: experimental
last_updated: 2026-09-25
id: BEN-001
domain: benchmarks
---

# Comparative testing (Benchmark)

Want to understand which model or Flow version handles your tasks better? Run them on the same set of examples and compare the results. Each variant is evaluated separately; you can export the data or use it for another evaluation.

## Who can use it

**Experimental capability** for `ADMIN` and `FLOW_CONFIGURATOR`. The section is hidden from the main menu. Open `/benchmark` in the installed application.

## Before you begin

Prepare a project, a task directory on the server, compatible Flows, agents, and models. For automatic evaluation, select a judge Flow. A task's reference answer is passed to evaluation but is not used as ordinary input to the variant being tested.

## How to run a comparison

1. Open `/benchmark/new` and select a project.
2. Add the tasks and variants you want to compare, then configure evaluation.
3. Create a test suite. Each variant × task pair gets a cell with its own result.
4. Monitor execution and compare scores. If an error occurs, you can rerun the cell or just its evaluation.
5. If the automatic evaluation needs correcting, add an explicit override with a comment.
6. Export the results. You can cancel an unfinished test suite.

## How to read the result

The summary shows execution results and scores by variant. Agent errors and judge errors belong to a specific cell — open its details first. A manual override changes the score but does not rerun the task.

The comparison applies to the selected tasks and conditions. Running a model again may produce a different answer, so one successful result does not guarantee the same outcome on the next task.

## Where to find it

In the application: `/benchmark`, `/benchmark/new`, `/benchmark/{suiteId}`.

## Further reading

- [Launching a Flow](../execution/run-launch.md)
- [Run Console and audit](../observability/run-observability.md)
- [Capability map](../../capability-map.md)
