---
key: capabilities/human-gates/gate-processing
title: Handling Human Gates
group: Human involvement
order: 20
status: implemented
last_updated: 2026-09-29
id: HITL-001
domain: human-gates
---

# Handling Human Gates

A Human Gate is a Flow step for obtaining input or a decision from a person. If the selected Run mode requires this Human Gate, execution pauses until a response arrives. Review the changes, add details to the task, or request rework. After the decision, execution follows the corresponding Flow branch.

Approval of a step's result does not mean advance approval of every agent command. Actions within an AI step depend on the agent, its settings, and the tools available to it.

## Who can use it

- Platform operators can see Human Gates across all teams.
- `PRODUCT_OWNER` and `TEAM_MEMBER` respond to Human Gates for projects within their team.

## Human Gate types

| Type | Purpose | Main actions |
| --- | --- | --- |
| Human input | Obtain missing information | Submit input |
| Human approval | Review a step's result | Approve, request rework |

## Gate modes

The `gate_mode` is set at launch and determines which Human Gates require a response.

| Mode | Behavior |
| --- | --- |
| `require_all_gates` | All Human Gates require a response. Use this for a first Run with human review. |
| `require_po_gates_only` | Only Human Gates with `PRODUCT_OWNER` in `allowed_roles` require a response. All other Human Gates, including those without a role list, are skipped. |
| `skip_all_gates` | All Human Gates are skipped without a human response. |

When Human Input is skipped, the process automatically follows the `on_submit` transition; when Human Approval is skipped, it follows `on_approve`. A `gate_auto_skipped` event is recorded in the audit trail. Having a Human Gate in the graph does not by itself guarantee a pause for approval.

Decide whether to remove control points after validating the workflow on real tasks and assessing benefits and potential risks. The assessment may justify retaining approvals. For each Human Gate, define the reviewer, decision criteria, blocked action, and escalation path for disagreements.

## How to use it

1. Open a pending Human Gate in the approval inbox or on the Run card.
2. Read the summary and review artifacts, file changes, and the log. If needed, ask the agent a question in the Human Gate chat.
3. For Human Input, provide the missing information. For Human Approval, accept the result or describe what needs to be fixed.
4. Submit your response. Your decision and its time are recorded in the history, and the Run continues along the corresponding transition.

## Rework

Rework returns work to a selected allowed step with corrective instructions. Returns can originate from a Human Gate or an AI node along routes defined in the Flow. An AI node can have several return targets: a code defect calls for implementation rework, while an incorrect assumption in requirements calls for a specification update. Requirement changes should remain visible in the revised specification.

- Instructions can apply to the entire result, a file, or a selected fragment.
- Rework settings determine whether to resume the previous AI session and preserve changes from the failed attempt.
- If you choose to roll back changes, the platform restores the working files to the checkpoint before retrying. Edits made after that checkpoint are lost.

Rollback restores working files to the target step's checkpoint. It does not undo notifications already sent, publications, or changes to external systems; those actions may require separate recovery.

## Things to consider

- A decision for a closed Human Gate cannot be submitted again.
- A team user cannot see Human Gates for another team's projects.
- After a failure, refresh the Human Gate state: if the decision is already saved, you do not need to submit it again.
- If a response fails validation, the Human Gate remains open. Correct the data according to the error message and submit it again.

## Parameters and result

- Parameters: decision, comment or input data, rework feedback, and, if needed, model and chat session selection.
- Result: a closed Human Gate, an audit event, and continued Run execution.

## Where to find it

- In the application: `/gates-inbox`, `/human-gate`, `/gate-input`, `/gate-approval`, and the Human Gate tab in Run Console.

## Further reading

- [Manual rework (Human Takeover)](human-takeover.md)
- [Run lifecycle](../execution/run-lifecycle.md)
- [Human Gate Decision](../../../../spec/execution/gate_decision/spec.md)
- [Node Checkpoint](../../../../spec/execution/node_checkpoint/spec.md)
