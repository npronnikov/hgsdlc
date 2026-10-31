---
key: capabilities/human-gates/gate-processing
title: Handling Human Gates
group: Human involvement
order: 20
status: implemented
last_updated: 2026-10-31
id: HITL-001
domain: human-gates
---

# Handling Human Gates

A Human Gate pauses a Run for input or a decision when the selected gate mode requires it. Approval concerns the step result; it does not pre-approve every command executed inside an AI step.

## Who can use it

A team user has one team and one role: `PRODUCT_OWNER`, `TEAM_MEMBER`, `DEV`, `QA`, or `SA`. There are no specializations. DEV/QA/SA have the general TEAM_MEMBER capabilities in their own team, including technical launch, project settings and schedules. This does not grant product owner launch or operator permissions.

For human approval, `assignee` is an exact team role, defaulting to `TEAM_MEMBER` when omitted. It is not a named person: different eligible users may make the initial and final decisions. ADMIN/FLOW_CONFIGURATOR can act as assignee in an allowed phase. They cannot take a reviewer slot using their global role. Users with access to the Run can read its code, decisions and comments.

Human input retains its separate `allowed_roles`, validation and Submit/Rework contract.

## Gate modes

| Mode | Behavior |
| --- | --- |
| `require_all_gates` | Wait at every human gate. |
| `require_po_gates_only` | Approval waits only for effective `assignee: PRODUCT_OWNER`. Having PO only in `reviewers` does not cause a wait. Human input still checks PRODUCT_OWNER in `allowed_roles`. |
| `skip_all_gates` | Follow `on_approve` or `on_submit` automatically, without a review cycle. |

Skipped gates record `gate_auto_skipped`. Benchmark manual mode follows the same role rules; automatic benchmark mode rejects human mutations.

## Approval phases

| Phase | Available actions |
| --- | --- |
| Initial assignee decision | Direct Approve/Rework; with configured reviewers, Approve and start review or Rework and start review. |
| Review in progress | Each reviewer comments and submits one final Approve/Rework. Assignee/operator may comment. Direct decisions and takeover are blocked. |
| Final assignee decision | After disagreement, assignee/operator chooses Approve/Rework. A second review cycle is unavailable. |
| Closed | Decisions, reviewer slots and comments are read-only for anyone with Run access. |

Start review stores the initial verdict and, for Rework, its instruction, keep/discard and AI session policy. It creates one required slot per configured reviewer role. Reading a gate does not claim a slot. The first explicitly submitted verdict atomically claims it; another user of the same role cannot decide in that slot. Comments and replies do not claim slots. The interface asks for confirmation before submitting an immutable verdict. A simultaneous losing claimant receives a conflict and must refresh. There is no release, reassignment or reviewer takeover. Final reviewer verdicts are immutable.

Ownership follows the saved user ID. A username or role change does not transfer it; the owner must remain enabled and retain Run access. Reviewers do not choose rework policies, edit code or use takeover.

Aggregation waits for every slot. It closes automatically only when every verdict matches the initial verdict; otherwise the assignee makes the final decision. Automatic decisions show SYSTEM as final actor and retain the human initiator separately. Returning through `on_rework` creates a new gate instance with its own possible review cycle, retaining the old history.

## Example with two reviewers

For product owner approval with development and QA review, add this to `human_approval`:

```yaml
assignee: PRODUCT_OWNER
reviewers:
  - DEV
  - QA
```

Publish the Flow and launch it with `require_all_gates` or from the product owner interface. At the open gate, the product owner chooses Approve/Rework and starts review. DEV and QA each submit a separate verdict; comments do not claim slots. If both agree with the initial verdict, the gate closes automatically. If either disagrees, the product owner makes the final decision. See the [step-by-step guide and complete node YAML](../../../../user-guide/flow-authoring/multiple-approval-review.en.md).

## Comments and rework

Select code on the BASE or HEAD side and save a review comment. Save immediately persists it with a server ID, author, repository, path, revisions, range and selected text. It does not wait for a verdict. Each comment starts a discussion. Use the **General comment** composer at the end of Discussions to start a conversation about the gate without selecting code or opening a file. Scroll past the existing discussions to reach the form. General discussions remain visible when the selected-file filter is enabled; the filter restricts only code discussions. Saving one returns the panel to All so the new discussion is visible. The Discussions panel shows all gate discussions, offers a selected-file filter and lets participants reply. Replies persist immediately with author, role and time in a flat list beneath their root. Editing, deletion and resolve are unavailable. History shows the saved snippet even after files change, disappear or the workspace is cleaned. A Git SHA does not reproduce uncommitted content; the saved snippet preserves that selection.

The manual gate header and role status tooltips show the current profile display names of the initial decision author and each reviewer. Renamed participants update on the next review refresh or reopening closed history. Unclaimed roles have no participant name; missing or blank profiles fall back to saved logins.

Code comments, general comments and replies show the author's current profile display name. After an administrator renames an author, existing messages show the new name on the next discussion refresh or reopening, including closed gates. If the profile was deleted or its name is blank, the saved login is shown. Message identity, content, timestamps and context are retained.

Configured assignee/reviewer participants, operators and existing slot owners may discuss an open gate while retaining Run access, including after their own verdict. Another user owning the role slot does not block discussion. Closed gates have read-only history.

A compact status and action row sits above files and code. It has no heading or separate review-details panel. The Discussions panel collapses and resizes, and code, files and discussions scroll independently. Narrow screens show one auxiliary pane at a time. Code discussions show saved selections in a distinct code block. The repository/path/range link opens the file and highlights the saved range only when context matches exactly; revision SHA rows are hidden. Changed or unavailable files retain their historical snippet. General-comment and reply drafts survive file changes, filtering, panel collapse and failed sends within the selected gate. General and inline-comment drafts and uncertain retries stay separate. Closed gates retain drafts with fresh sending disabled; **Retry original request** can replay an uncertain request exactly.

The backend composes final Rework from the current assignee instruction, decision context and a separately labelled discussion context. `rework_instruction` includes comments on the initial assignee decision, reviewer verdicts and final assignee decision; after disagreement it also preserves the initial rework instruction. Decision history identifies the stage, author, role and verdict. Earlier instructions and decision comments are quoted context; the current assignee instruction remains the controlling task. Unanimous Rework includes the initial decision only once. Discussion roots use `created_at, id` order, with replies ordered the same way within each root. Each message carries attribution and a root reference. All messages accepted before finalization are included, before, during and after review. General discussion roots and replies are included without file metadata. Verdict comments remain stored separately from discussion roots and available in their original fields. Approve retains comment history without passing a rework instruction onward.

One `${(step["review-node"].rework_instruction)!""}` substitution in the target node's `instruction` passes all feedback, where `review-node` is the review node ID. There is no automatic prompt injection without that substitution. The text is frozen at finalization and reused during recovery; previously closed decisions and already saved finalization intents are not rebuilt.

Keep changes preserves the working result. Discard restores the target checkpoint, including staged changes. The session policy selects a new AI session or resumes an eligible prior session; resume is unavailable when its prerequisites are missing. Automatic Rework uses the policies stored at review start; final assignee Rework uses that final decision's explicit policies. Both remain recorded in decision history. Workspace restoration cannot undo external publications or notifications.

The row puts role statuses and Approve/Rework buttons on one line. Before review starts, the Assignee decision label is replaced by the approval route: the assignee role with a blue active clock and every configured reviewer role with a gray pending clock. Without reviewers only the assignee appears. Each submitted status shows the role, saved username and status icon. The initial verdict uses the review initiator; reviewer statuses use their saved slot owners. A pending unclaimed role shows its role and clock without an invented username. Gray clocks indicate pending decisions, blue clocks indicate work in progress, green checkmarks indicate approval and red crosses indicate rework requests. Hovering or focusing an icon shows its status text. Enter a decision comment in the modal after choosing an action; cancellation retains the draft. State refreshes automatically. Conflict or error messages offer to reload the current state.

## Takeover and recovery

Assignee/operator takeover is available in the initial and final phases and returns to the phase it started from. It is blocked during review. A completed takeover can approve through the existing final decision path.

After a conflict, the comment dialog offers **Refresh review**. Refresh reads both current permissions and saved comments, retains the draft/selection, and does not submit it. If either read fails, Save remains blocked. After successful recovery, inspect the current state and deliberately choose Save again. After an uncertain response, **Retry original request** reuses its request ID. Completed request replay returns the original acknowledgment; refresh reads current state.

## Flow contract change

For `human_approval`, use one `assignee` role and optional nonempty, unique `reviewers` excluding the effective assignee. `allowed_roles` is rejected even when null or empty. Existing flow versions, active approval runs, snapshots and local inline drafts are not converted. Owners must manually publish updated flows and finish/cancel old active runs before the coordinated backend/frontend rollout. Human input keeps `allowed_roles`.

## Where to find it

Open `/gates-inbox`, `/human-gate`, `/gate-input`, `/gate-approval`, or the Human Gate tab in Run Console. Closed gates remain readable independently of the current gate and workspace.

## Further reading

- [Manual rework (Human Takeover)](human-takeover.md)
- [Launching a Flow](../execution/run-launch.md)
- [Run lifecycle](../execution/run-lifecycle.md)
