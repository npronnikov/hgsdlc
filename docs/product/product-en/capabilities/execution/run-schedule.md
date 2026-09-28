---
key: capabilities/execution/run-schedule
title: Scheduled runs
group: Execution
order: 19
status: implemented
last_updated: 2026-09-25
id: RUN-003
domain: execution
---

# Scheduled runs

Set a schedule when you need the same process regularly. For example, you can run a prepared Flow every night. You also choose what to do if the previous run has not finished yet.

## Who can use it

- `ADMIN` and `FLOW_CONFIGURATOR` manage all schedules.
- `TEAM_MEMBER` manages schedules for projects within their team.
- `PRODUCT_OWNER` does not manage schedules.

## How it works

1. Select a project and a published Flow.
2. Set the cron expression, time zone, and launch parameters.
3. Decide how to handle overlapping runs: skip the new run, queue one run, or run in parallel.
4. Enable the schedule and check the next run time.
5. If needed, pause the schedule or run it immediately without waiting for the next scheduled time.

## Overlap strategies

| Strategy | Behavior while the previous Run is active |
| --- | --- |
| `SKIP` | The new run is skipped. |
| `QUEUE_ONE` | One pending run is retained. |
| `START_ANYWAY` | A new Run is created in parallel. |

## Things to consider

- If the cron expression or time zone is invalid, correct it before saving.
- If a scheduled run did not start, open the schedule and read the error message.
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
