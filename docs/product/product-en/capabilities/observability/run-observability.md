---
key: capabilities/observability/run-observability
title: Run Console, audit, and diagnostics
group: Observability
order: 27
status: implemented
last_updated: 2026-09-25
id: OBS-001
domain: observability
---

# Run Console, audit, and diagnostics

Start with Run Console to understand what is happening with a task. It brings together process steps, logs, code changes, and human decisions. If something fails, open the specific step and read its error message.

## Who can use it

- Platform operators see Runs from all teams.
- Team users see Runs from their projects.
- `PRODUCT_OWNER` can view accessible Runs but cannot perform technical Run Console operations.

## How it works

1. Open the Run list and use filters to find the Run you need.
2. Open its details: you can see the status, launch source, project, Flow, selected model, and publication status.
3. Use the graph and timeline to find current and completed steps.
4. Open a step's details, its stdout/stderr output, and token usage if the agent reports it.
5. Review artifacts and code changes.
6. Check the sequence of audit events.
7. Open an open Human Gate or choose an available Run management action.

## Diagnostic views

| View | Question it answers |
| --- | --- |
| Run list and details | Where is the process, and how did it finish? |
| Graph and timeline | Which path through the Flow was actually executed? |
| Node log | What did the step executor report? |
| Code and changes | Which files changed? |
| Artifacts | Which documents and other outputs were created? |
| Audit | Who changed the state, and when? |
| Agent context | What context did the agent receive? |

## Things to consider

- After the working directory is cleaned up, its files are no longer available, but you can still open the Run history.
- Partially available data is shown with diagnostics instead of hiding the entire Run.
- The Run list and details are limited to the user's access scope.

## Where to find it

- In the application: `/run-console` and the audit, artifacts, and agent context sections.

## Further reading

- [Run lifecycle](../execution/run-lifecycle.md)
- [Workspace, code, and artifacts](../artifacts/workspace-code-artifacts.md)
- [Handling Human Gates](../human-gates/gate-processing.md)
- [Run Lifecycle](../../../../spec/execution/run_lifecycle/spec.md)
- [Artifacts](../../../../spec/execution/artifacts/spec.md)
