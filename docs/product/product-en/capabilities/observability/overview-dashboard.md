---
key: capabilities/observability/overview-dashboard
title: Development status overview
group: Observability
order: 29
status: implemented
last_updated: 2026-09-25
id: OBS-003
domain: observability
---

# Development status overview

Open Overview after signing in: the summary helps you see which processes are running, where errors have occurred, and which approvals are waiting for a response. From there, you can go directly to the relevant Run or Human Gate.

## Who can use it

All signed-in users. Metrics, recent Runs, and Human Gates are calculated within their access scope.

## How it works

1. Open Overview after signing in.
2. Check the platform status and the time it was last observed.
3. Review the number of active Runs, pending Human Gates, and recent errors.
4. Review published and draft Flows, audit events, and how long decisions have been pending.
5. Go to a pending Human Gate or open the details of the Run you need.

## Metrics

- active Runs;
- Human Gates waiting for input or a decision;
- unsuccessful Runs over the past 24 hours;
- median and maximum Human Gate waiting time;
- published and draft Flows;
- audit events over the past 24 hours;
- recent Runs and incoming approvals.

## Things to consider

- An unavailable health signal is displayed as degraded/unavailable and does not hide other data.
- If you have just installed HG SDLC, empty lists are normal: they fill up after the first Runs.
- The summary is limited to the user's access scope. The separate Analytics section has [a different access restriction](analytics.md).

## Parameters and result

- Parameters: the current user and their access scope.
- Result: an aggregated summary and links to items that need attention.

## Where to find it

- In the application: `/overview`.

## Further reading

- [Run Console and audit](run-observability.md)
- [Handling Human Gates](../human-gates/gate-processing.md)
- [Server status](platform-state.md)
