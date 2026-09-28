---
key: journeys/guided-development
title: "Journey: guided development"
group: User journeys
order: 5
status: active
last_updated: 2026-09-28
---

# Journey: guided development

After [your first run](first-project.md), try the workflow on your own task: choose a prepared Flow, follow its changes, and review the result at approval.

## Who participates

`PRODUCT_OWNER` launches Product Pipeline for their team. `ADMIN`, `FLOW_CONFIGURATOR`, and `TEAM_MEMBER` with project access use the technical launch form. The agent performs AI steps, while a person responds to Gates within their permissions.

## Follow the workflow

1. Select a project, Flow, repositories, branches, model, and publication mode. For this human review scenario, use the `require_all_gates` approval mode. Describe the task so that its result can be verified.
2. Wait for the preflight check. If the required model is unavailable, confirm a suitable replacement or correct the settings.
3. Open the created Run. The platform saves its parameters and prepares working files, project rules, and catalog components.
4. Follow the graph and log. A checkpoint is saved before the first execution of an AI node; expected changes and artifacts are checked after the step.
5. When the workflow reaches a Gate, review the changes and respond to the request. You can accept the result, provide more information, request rework, or fix files manually.
6. After the graph completes successfully, check publication. For new runs, the result is sent to Git according to the selected mode; status is shown separately for each repository.

## How to give useful feedback

Instead of “make it better,” specify exactly what needs to change and how to verify the fix. For example: “Name the missing field in the error message and add a test for an empty value.” When requesting rework with rollback, remember that changes after the selected checkpoint will be removed.

## If execution stops

| What you see | What to do |
| --- | --- |
| Human Input | Provide the missing information. |
| Human Approval | Review the result and accept it or submit feedback. |
| Step error | Read the log and fix the cause; retry the step if the action is available. |
| `CRASHED` after a backend restart | Open the details and select Recover if the working directory has not been cleaned up. |
| `PUBLISH_FAILED` | Fix the cause of the Git push failure and retry publication. |

Run history saves states, step attempts, and Gate decisions. Files remain available until the working directory is cleaned up. For older runs in `local` mode, the result remains only in that directory.

## Further reading

- [Launching a Flow](../capabilities/execution/run-launch.md)
- [Run lifecycle](../capabilities/execution/run-lifecycle.md)
- [Processing Human Gates](../capabilities/human-gates/gate-processing.md)
- [Human takeover](../capabilities/human-gates/human-takeover.md)
- [Workspace, code, and artifacts](../capabilities/artifacts/workspace-code-artifacts.md)
- [Publishing a result](publish-result.md)
