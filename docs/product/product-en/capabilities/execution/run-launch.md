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
| Simple Mode with a shared launch profile | `PRODUCT_OWNER` within their team |
| Schedule | The scheduler, on behalf of the user or policy that configured the schedule |
| External API | An external system with an API key |
| Benchmark | A platform operator |
| Flow Debug | `ADMIN`, `FLOW_CONFIGURATOR` |

Product owners use Simple Mode to launch and view Runs.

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

## Launching as a product owner

1. Open Run Launch, describe the task, and choose a project in your team.
2. Choose a launch profile shared with product owners. Check the Flow, repository, branch, publication mode, and Gate mode in the summary.
3. Select the send arrow or press Ctrl/Cmd+Enter. The Run opens in Simple Mode.

With `require_all_gates`, the Run waits for all required responses. Product owners can open their assigned Gates, including reviews assigned to them during the review phase. For other Gates, the console identifies the role that needs to respond, for example “Approval required from Developer”. With `require_po_gates_only`, the Run skips approvals assigned to other roles. With `skip_all_gates`, it skips all Gates.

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

- In the application: `/run-launch`, and the “Rerun” action in Run Console.

## Further reading

- [Run lifecycle](run-lifecycle.md)
- [Schedules](run-schedule.md)
- [External API](../integrations/webhooks-external-api.md)
- [Run Lifecycle](../../../../spec/execution/run_lifecycle/spec.md)
- [Workspace Initialization](../../../../spec/execution/workspace_initialization/spec.md)
- Model selection and rerunning are described in the [2.1 release notes](../../../../releases/release-notes-2.1.0.md).
