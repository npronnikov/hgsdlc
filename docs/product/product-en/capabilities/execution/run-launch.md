---
key: capabilities/execution/run-launch
title: Launching a Flow
group: Execution
order: 17
status: implemented
last_updated: 2026-11-14
id: RUN-001
domain: execution
---

# Launching a Flow

Choose a task, project, and Flow — HG SDLC creates a separate Run. It stores the parameters, selected component versions, repositories, and model so you can understand the result later.

## Ways to launch a Flow

| Launch source | Who can use it |
| --- | --- |
| Run Console | `ADMIN`, `FLOW_CONFIGURATOR`, and `TEAM_MEMBER`/`DEV`/`QA`/`SA` within their team |
| Product owner interface (experimental) | `ADMIN`, `FLOW_CONFIGURATOR`, and `PRODUCT_OWNER` within their team |
| Schedule | The scheduler, on behalf of the user or policy that configured the schedule |
| External API | An external system with an API key |
| Benchmark | A platform operator |
| Flow Debug | `ADMIN`, `FLOW_CONFIGURATOR` |

The product owner interface is experimental and simplified. It focuses on the task, progress, results, and human decisions; technical graph configuration remains in the Flow editor.

## Before you begin

- The project is active and contains the selected repositories.
- The Flow version is valid for the selected type of Run.
- The AI agent and required model are available, or a valid replacement has been confirmed.

## How it works

The following steps apply to the technical launch form for `ADMIN`, `FLOW_CONFIGURATOR`, and `TEAM_MEMBER`/`DEV`/`QA`/`SA` with project access. Use the separate procedure below for the product owner interface.

1. Select a project and a published Flow, and describe the task.
2. Set the required environment variables, AI session mode, and publication mode. For Flow `env_fields`, the form shows their titles and hints; it also offers variables used by command nodes before launch. Select a [Gate mode](../human-gates/gate-processing.md#gate-modes): `require_all_gates`, `require_po_gates_only`, or `skip_all_gates`. Use `require_all_gates` for human review at every Human Gate.
3. Select repositories, map their names (aliases) to the Flow, and specify branches.
4. Select a model. If it is unavailable, review the suggested replacement or correct the agent settings.
5. After selecting the project and Flow, wait for the MCP ref check. If a server is unavailable, the form shows node → server mappings; correct the settings before launch.
6. Launch the process. HG SDLC validates permissions, dependencies, and parameters, stores them in the Run, and prepares the working directories.
7. Go to Run Console to monitor the steps and respond to approval requests.

## Launching through the product owner interface

1. Select your team’s project and a prepared Flow, and describe the task.
2. Before launching, confirm that approval gates requiring a product owner’s response use `assignee: PRODUCT_OWNER`; human input gates still include `PRODUCT_OWNER` in `allowed_roles`.
3. Start the workflow and follow its results and requests for human participation.

The product owner interface fixes `gate_mode=require_po_gates_only` and `publish_mode=branch`: this form does not offer review at every Human Gate or PR publication. Approval gates whose effective assignee is not PRODUCT_OWNER pass automatically, even when PO is a reviewer. Human input gates without PRODUCT_OWNER in `allowed_roles` also pass automatically. A Human Gate in the graph does not guarantee a pause. If every Human Gate needs a response, an authorized user must use the technical launch form with `require_all_gates`.

Manual and scheduled launches freeze approval assignee/reviewer roles from the selected Flow version; neither assigns the launching user personally. Update and publish approval YAML manually before launch: `allowed_roles` is rejected for human approval, and old runs/snapshots are not converted. Finish or cancel old active runs before rollout. Human input keeps its own `allowed_roles` contract.

## Things to consider

- An unavailable model requires explicit confirmation of the suggested replacements or blocks launch.
- Launch stays blocked while the MCP check is pending, reports unavailable refs for the selected project, or fails to complete.
- Inconsistent project and Flow aliases are rejected.
- If the working branch is in use, select a free branch or finish the blocking Run.
- Rerunning a completed Run opens a form with its saved parameters and warns about unavailable dependencies.
- Outbound webhooks are configured in project settings and apply automatically to that project's Run events when enabled. You do not select destinations at launch.

## Parameters and result

- Parameters: project, Flow version, task description, variables, repositories, modes, and model.
- Result: a Run ID, launch source, saved parameters, and initial status.

## Where to find it

- In the application: `/run-launch`, `/product-pipeline`, and the “Rerun” action in Run Console.

## Further reading

- [Run lifecycle](run-lifecycle.md)
- [Schedules](run-schedule.md)
- [External API](../integrations/webhooks-external-api.md)
- [Run Lifecycle](../../../../spec/execution/run_lifecycle/spec.md)
- [Workspace Initialization](../../../../spec/execution/workspace_initialization/spec.md)
- Model selection and rerunning are described in the [2.1 release notes](../../../../releases/release-notes-2.1.0.md).
