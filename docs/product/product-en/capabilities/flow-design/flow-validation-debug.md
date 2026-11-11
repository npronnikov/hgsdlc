---
key: capabilities/flow-design/flow-validation-debug
title: Flow validation and debug Runs
group: Flow design
order: 16
status: implemented
last_updated: 2026-11-11
id: FLW-002
domain: flow-design
---

# Flow validation and debug Runs

Test a draft Flow on a test project before publishing it. You can see how steps execute, where errors occur, and what changes in the code. Final publication of a debug Run keeps its result local, without a push or PR/MR. External gates can push the working branch for CI and perform other external actions.

## Who can use it

`ADMIN` and `FLOW_CONFIGURATOR`.

## Before you begin

- A draft Flow is open in the editor.
- An accessible project is selected, and the required environment variables and task description are entered.
- The user clicks “Debug run”.

## How it works

1. Open the draft in the editor, select a test project, and specify the task and required variables.
2. Click “Debug run”. The platform validates the YAML, graph, dependencies, and contracts.
3. If validation succeeds, a Run is created with `debug_mode` and the source `flow_debugger`. The server selects `publish_mode=local` and assigns the local working branch `debug/<runId>`.
4. Monitor the graph, log, and code changes; respond to Human Gates as execution progresses.
5. If an error occurs, read the diagnostics. After a failure or stop, you can continue an eligible debug Run from a selected attempt's checkpoint if the saved draft is compatible and the Workspace is available.
6. After a successful Run, open Actions → Publication and choose a minor or major draft Flow version. Publishing the Flow version is a separate action; it does not push the debug Run result to remote Git.

## Things to consider

- A schema error blocks Run creation.
- If a model or catalog dependency is unavailable, preflight validation or launch fails. Read the error message and check the model settings or catalog references. MCP refs unavailable for the selected project appear before launch as node → server mappings and block launch.
- If the error does not allow a retry, the node retry action is unavailable.
- The local debug branch and checkpoints remain available until the Run Workspace is cleaned up. A Git rollback does not undo external actions.

## Parameters and result

- Parameters: draft Flow, project, task description, environment variables, and model selection.
- Result: a separate debug Run and diagnostic data; a published Flow version is not created automatically.

## Where to find it

- In the application: `/flow-debug?flowId=...&runId=...`.

## Further reading

- [Changes in 2.4.0](../../../../releases/release-notes-2.4.0.md) (Russian)
- [Editing a Flow](flow-authoring.md)
- [Launching a Flow](../execution/run-launch.md)
- [Run Console and audit](../observability/run-observability.md)
- [Node Validation](../../../../spec/execution/node_validation/spec.md)
- [Debug continuation guide (Russian)](../../../../user-guide/flow-authoring/validation-and-debug.md#продолжение-debug-run-с-checkpoint)
- Flow Debug capabilities are described in the [2.1 release notes](../../../../releases/release-notes-2.1.0.md).
