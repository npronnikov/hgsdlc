---
key: capabilities/execution/run-schedule
title: Scheduled Runs
group: Execution
order: 19
status: implemented
last_updated: 2026-09-25
id: RUN-003
domain: execution
---

# Scheduled Runs

Set a schedule when you need the same process regularly. For example, you can run a prepared Flow every night. You also choose what to do if the previous Run has not finished yet.

## Who can use it

- `ADMIN` and `FLOW_CONFIGURATOR` manage all schedules.
- `TEAM_MEMBER` manages schedules for projects within their team.
- `PRODUCT_OWNER` does not manage schedules.

## How it works

1. Select a project and a published Flow.
2. Set the cron expression, time zone, and launch parameters.
3. Decide how to handle overlapping Runs: skip the new Run, queue one Run, or run in parallel.
4. Enable the schedule and check the next run time.
5. If needed, pause the schedule or run it immediately without waiting for the next scheduled time.

## Overlap strategies

| Strategy | Behavior while the previous Run is active |
| --- | --- |
| `SKIP` | The new Run is skipped. |
| `QUEUE_ONE` | One pending Run is retained. |
| `START_ANYWAY` | A new Run is created in parallel if global settings permit it. |

Global parallel-run restrictions take precedence. When the same project and target branch are occupied, `SKIP` consumes the window, `QUEUE_ONE` waits, and `START_ANYWAY` reports a block. Manual Runs and other schedules also count. When parallel Runs are allowed, `SKIP` and `QUEUE_ONE` still account for active Runs from their own schedule.

A Run in `publish_failed` does not count as an overlap: its work is finished and only the publication waits for a retry, so the schedule keeps launching. For manual Runs under the parallel-run restriction such a Run still occupies the branch.

The form warns when `START_ANYWAY` is selected while parallel Runs are disabled. The schedule list shows the error code and reason, including the blocking Run ID and status. “Run now” makes an immediate attempt without queuing it and also respects the global restriction.

## Things to consider

- If the cron expression or time zone is invalid, correct it before saving.
- If a scheduled Run did not start, open the schedule and read the error message.
- If the project or Flow has changed, check the availability of the saved parameters before enabling the schedule again.

## Parameters and result

- Parameters: cron expression, time zone, overlap strategy, and Run parameters.
- Result: a manageable schedule with a status and next run time.

## Where to find it

- In the application: `/schedule`.

## Further reading

- [Launching a Flow](run-launch.md)
- [Run Schedule](../../../../spec/execution/run_schedule/spec.md)
- [Run Schedule technical design](../../../../spec/execution/run_schedule/design.md)
