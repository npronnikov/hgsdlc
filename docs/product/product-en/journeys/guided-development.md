---
key: journeys/guided-development
title: "Journey: guided development"
group: User journeys
order: 5
status: active
last_updated: 2026-11-09
---

# Journey: guided development

After [your first run](first-project.md), try the workflow on your own task: choose a prepared Flow, follow its changes, and review the result at approval.

## Who participates

`PRODUCT_OWNER` launches the experimental product owner interface for their team. `ADMIN`, `FLOW_CONFIGURATOR`, and `TEAM_MEMBER` with project access use the technical launch form. The agent performs AI steps, while a person responds to Gates within their permissions.

The product owner interface uses `require_po_gates_only` and branch publication (`branch`). It waits at approval gates with effective `assignee: PRODUCT_OWNER` and at human input gates with PRODUCT_OWNER in `allowed_roles`; other gates are skipped. PO only in reviewers does not retain an approval gate. Check the required approval settings before launch. If every Gate needs review, an authorized user launches through the technical form with `require_all_gates`.

## Follow the workflow

1. Select a project and Flow, and describe a verifiable task result. In the technical form, also select repositories, branches, model, and publication mode; choose `require_all_gates` for review at every Gate. The product owner interface uses the fixed modes described above.
2. For a technical launch, wait for model preflight: confirm a suggested replacement or correct the settings. If the product owner interface cannot start the task, inspect the error and involve someone with configuration permissions.
3. Open the created Run. The platform saves its parameters and prepares working files, project rules, and catalog components.
4. Follow the graph and log. New Runs save a checkpoint before every AI or command node attempt; expected changes and artifacts are checked after the step. Older Runs retain their previous checkpoint behavior.
5. When the workflow reaches a Gate, review the changes and respond to the request. You can accept the result, provide more information, request rework, or fix files manually.
6. After the graph completes successfully, check publication. For new runs, the result is sent to Git according to the selected mode; status is shown separately for each repository.

## Example: from specification to publication

Consider the task “add a Version button.” Prepare a Flow based on your SDD process, such as OpenSpec or Spec Kit. This illustrates a scenario design; it is not a catalog template guaranteed to be installed.

| Step | Work performed and handed to the next step |
| --- | --- |
| Specification — AI Node | The agent studies requirements and code, describes the button's placement, affected APIs and SDKs, compatibility, and validation criteria. The specification becomes input to implementation. |
| Specification approval — Human Approval Gate | A person reviews scope, decisions, and acceptance criteria. Feedback returns the work to specification preparation. |
| Code and tests — AI Node | The agent implements the agreed change, updates tests and, if needed, migrations, and retains review materials. |
| Automated checks — Command Node | Build, tests, and configured security checks run. Failures lead back to correction and another check; the loop has an exit condition and an iteration limit. |
| Acceptance — Human Approval Gate | A person receives changes, artifacts, and check results, then accepts the work or returns it to the appropriate step. |
| Completion and publication | A successful Terminal ends the route, after which the platform publishes changes in the selected mode, such as a branch or PR. |

A development stage can include several AI nodes, command checks, and approval. A graph node is not equivalent to a whole production stage. If information or a human choice is missing, add a Human Input Gate where needed. The graph snapshot, attempts, artifacts, and decisions remain in the history of the specific Run.

Define allowed return routes from Gates and AI Nodes: a code defect returns to implementation, while an incorrect assumption in requirements returns to specification. Requirement changes should remain visible in the agreed materials. Decide whether to remove control points after validating the scenario on real tasks and assessing benefits and risks; the assessment may show that approvals need to remain.

## How to give useful feedback

Instead of “make it better,” specify exactly what needs to change and how to verify the fix. For example: “Name the missing field in the error message and add a test for an empty value.” When requesting rework with rollback, remember that changes after the selected checkpoint will be removed.

Workspace rollback does not undo external actions: notifications already sent, publications, and changes to other systems may require separate recovery. To correct the result yourself, use [Human Takeover](../capabilities/human-gates/human-takeover.md): temporarily take the executor role in an IDE or the built-in editor, validate the edits, and return control to the workflow.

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
