# Multiple reviewers in Human Approval

A `human_approval` gate can request decisions from several roles. The assignee proposes an initial outcome, then each configured reviewer gives an independent verdict. [Русская версия](multiple-approval-review.md).

## Configure the Flow

```yaml
- id: review
  title: Review the change
  type: human_approval
  instruction: Check the diff and test results
  execution_context: []
  assignee: PRODUCT_OWNER
  reviewers:
    - DEV
    - QA
  allowed_actions:
    - approve
    - rework
  on_approve:
    transition: done
  on_rework:
    transition: implement
```

`assignee` is one role, not a named user. Allowed roles are `PRODUCT_OWNER`, `TEAM_MEMBER`, `DEV`, `QA`, and `SA`. When omitted, the effective role is `TEAM_MEMBER`. `reviewers` is an optional nonempty list of unique roles that excludes the assignee role. Do not use `allowed_roles` on `human_approval`, even as an empty list; that field belongs to `human_input`. Publish a new Flow version before launching: existing versions and Runs are not converted automatically.

Choose `require_all_gates` at launch when every human gate needs a response. The product owner interface uses `require_po_gates_only`: approval waits only when the effective assignee is `PRODUCT_OWNER`. A PO listed only among reviewers does not keep the gate open. `skip_all_gates` also skips review.

## Review workflow

1. A user with the assignee role opens the gate in Run Console or `/gates-inbox` and inspects the diff, artifacts, and discussions. They can choose direct Approve/Rework or, when reviewers are configured, Approve/Rework **and start review**. For Rework, they provide an instruction and changes/AI session policy.
2. HG SDLC creates one required slot per reviewer role. A reviewer may comment on code or the gate and then submit one final Approve/Rework verdict. Reading and commenting do not claim a slot; the first submitted verdict assigns that slot to the user. Another user with the same role cannot vote in that slot.
3. The system waits for every role. If every reviewer agrees with the assignee's initial verdict, the gate closes automatically. If any reviewer disagrees, the assignee (or an authorized operator) makes the final Approve/Rework decision. The same gate cannot be sent for a second review cycle.
4. Decisions and discussions remain in Run history. After closure, the gate is read-only. Returning through `on_rework` may create a new gate attempt with a new review cycle.

A reviewer verdict cannot be changed, released, or reassigned. A global operator role does not grant a reviewer slot. During review, the assignee may comment but cannot directly close the gate or start takeover. If two people with the same role submit simultaneously, one gets a conflict; refresh the review before acting again.

When you request rework and keep changes in isolated attempt session mode, the **Coding agent session** field defaults to **Resume Previous Session** when a saved session is available for the target AI step. You can select **Start New Session** instead. If there is no eligible session or you discard changes, the form selects a new session.

On Rework, the platform collects the assignee instruction, decisions, and discussions in `rework_instruction`. To pass them to the next AI/command node, include `${(step["review"].rework_instruction)!""}` in its `instruction`, replacing `review` with the approval node ID. Feedback is not added to the instruction automatically.

[Node types](nodes.md) · [Roles and permissions](../team-setup/roles-and-permissions.md) · [User guide](../README.md)
