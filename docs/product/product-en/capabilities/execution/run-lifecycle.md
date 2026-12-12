---
key: capabilities/execution/run-lifecycle
title: Managing the Run lifecycle
group: Execution
order: 18
status: implemented
last_updated: 2026-12-12
id: RUN-002
domain: execution
---

# Managing the Run lifecycle

The Run card shows what is executing now and whether your participation is needed. From here, you can stop the process, retry a step, or recover an interrupted Run. Available actions depend on the Run state and your permissions.

## Who can use it

- `ADMIN` and `FLOW_CONFIGURATOR` manage Runs across all teams.
- `TEAM_MEMBER` manages Runs for projects within their team.
- `PRODUCT_OWNER` views Runs within their team and responds to available Human Gates, but does not perform technical Run management operations.

The availability of a specific action also depends on the Run's state.

## What the platform does

1. The platform assigns the Run to a ready worker. The worker prepares the workspace and takes the first node from its queue.
2. The runtime selects the next step. New Runs save a separate checkpoint before every AI or command node attempt for retry and rework. Older Runs retain the checkpoint from the first entry into the node.
3. After the step, the platform checks the exit code, expected changes, and artifacts.
4. Selects the next step according to the Flow transition.
5. At a Human Gate, puts the Run into a state waiting for human input if the [Gate mode](../human-gates/gate-processing.md#gate-modes) requires it. Otherwise, it automatically follows the Human Gate transition.
6. After a response to an open Human Gate, continues the process or returns the work for rework.
7. After the graph completes successfully, starts publication. The final Run status also reflects its result.

## Control actions

| Action | When it applies | Result |
| --- | --- | --- |
| Resume | The Run is waiting for a permitted continuation | Execution returns to the graph. |
| Stop | The Run is active | The Run shows `STOPPING` while the worker shuts down its processes. It moves to `CANCELLED` once the worker confirms the stop. |
| Retry | The error allows a retry | The step eligible for another attempt is retried. |
| Recover | The Run is `CRASHED` and its working directory has not been cleaned up | Your action starts Run recovery. |
| Publish retry | The Run is `PUBLISH_FAILED` | Only publication is retried. |
| Save to `failure/<runId>` | The Run is `FAILED`, the mode is not `local`, the Run directory exists and has not been cleaned up, and at least one selected repository has a `repoUrl` | On confirmation, a separate snapshot is captured and pushed to a remote branch; when the saved Run baseline is available, committed but unpublished changes (for example, approved at a gate) are also detected. The outcome is shown per repository. |

## Things to consider

- An error during an automatic retry ends the Run with diagnostics instead of leaving it in `RUNNING`.
- When a worker returns, a Run it interrupted moves from `RUNNING` to `CRASHED`. If the Run is eligible, select Recover on its card.
- If the workspace owner is unavailable, you can still open the Run card and saved history. The file tree, diffs, and attempt logs become available again when the owner returns with its volume.
- Interrupted publication moves from `WAITING_PUBLISH` to `PUBLISH_FAILED`; use publication retry for it. These operations do not resume automatically.
- An invalid transition, an exceeded loop limit, or a node contract violation results in a controlled failure.
- Repeating a control action depends on the current Run state. After a network failure, refresh the Run card first.
- Failure-snapshot availability does not depend on the error code, publication state, a failed node, or a checkpoint. It does not change Run status, publication, PR state, or node retry eligibility. If only some repositories are pushed, retry pushing the captured snapshots.

## Parameters and result

- Parameters: Flow snapshot, launch parameters, and Human Gate decisions.
- Result: final status, node attempts, artifacts, audit trail, and publication status.

## Where to find it

- In the application: `/run-console`, `/flow-debug`.

## Further reading

- [Handling Human Gates](../human-gates/gate-processing.md)
- [Workspace, code, and artifacts](../artifacts/workspace-code-artifacts.md)
- [Run Lifecycle](../../../../spec/execution/run_lifecycle/spec.md)
- [Node Validation](../../../../spec/execution/node_validation/spec.md)
- [Node Checkpoint](../../../../spec/execution/node_checkpoint/spec.md)
- [Agent Quarantine](../../../../spec/execution/quarantine/spec.md)
