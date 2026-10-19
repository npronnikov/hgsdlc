# Gate discussion API

Discussion belongs to a specific `human_approval` gate. Code comments and context-free general comments are immutable roots; each root has a flat list of immutable replies. Read access requires an active account with current run access and does not require a workspace or a current gate.

## Read and create roots

`GET /api/runtime/gates/{gateId}/review-comments` returns the existing list of root objects with `context_type: "CODE" | "GENERAL"` and `replies: []` on each root. Roots and each root's replies are ordered by `created_at`, then `id`. Replies are loaded in one batch for the gate.

`POST /api/runtime/gates/{gateId}/review-comments` creates a general root when only a nonblank `body` and canonical UUID `client_request_id` are supplied:

```json
{
  "body": "Please consider the rollout implications across repositories.",
  "client_request_id": "11111111-1111-4111-8111-111111111111"
}
```

The response has `context_type: "GENERAL"`, `repository_alias: null`, `file_path: null`, `diff_side: null`, `base_sha: null`, `head_sha: null`, `range: null`, `selected_text: null`, and an empty `replies` array. Context fields may also be explicitly null. General roots need no Git or file lookup. They use the same author, gate, timestamp and request metadata as code roots, and support the same reply endpoint.

Existing complete code requests remain compatible and return `context_type: "CODE"`; repository, full commit SHAs, selection range and selected text retain their existing validation. All seven context fields (`repository_alias`, `file_path`, `diff_side`, `base_sha`, `head_sha`, `range`, `selected_text`) must be absent/null together or supplied completely. Partial context, incomplete range or blank body returns `400` without saving a root or receipt.

Legacy `reviewer_role` and `expected_slot_version` are accepted but do not restrict discussion, check a slot version, or claim a slot. The discriminator is inferred from stored context; it is not a new command parameter.

## Create a reply

`POST /api/runtime/gates/{gateId}/review-comments/{commentId}/replies`

```json
{
  "body": "Please preserve the existing validation here.",
  "client_request_id": "11111111-1111-4111-8111-111111111111"
}
```

The optional `Idempotency-Key` header must be the same canonical UUID as `client_request_id`. The successful response contains:

```json
{
  "id": "22222222-2222-4222-8222-222222222222",
  "gate_id": "33333333-3333-4333-8333-333333333333",
  "root_comment_id": "44444444-4444-4444-8444-444444444444",
  "author_user_id": "55555555-5555-4555-8555-555555555555",
  "author_username": "reviewer",
  "author_display_name": "Иван Петров",
  "author_role": "SA",
  "body": "Please preserve the existing validation here.",
  "created_at": "2026-10-11T12:00:00Z",
  "client_request_id": "11111111-1111-4111-8111-111111111111"
}
```

Replies use the saved root and require no Git or filesystem lookup. A reply cannot target another reply. Edit, delete and resolve endpoints are absent.

## Author display names

Every root and reply response, including direct creation responses, includes `author_display_name` resolved from the current profile by `author_user_id`. For example, `author_username: "reviewer"` can accompany `author_display_name: "Иван Петров"`. Discussion headers show the display name. Existing messages reflect an administrator's rename on the next successful refresh or reopening, including closed history without a workspace. Open gates use their existing polling; closed gates refresh when reopened or explicitly reloaded.

Saved usernames, author ids, role snapshots, message bodies, code context and timestamps remain unchanged. If an author no longer exists or has a null/blank profile name, the server uses that message's saved username as `author_display_name`. Disabled authors retain their usable display names in readable history. Clients fall back to `author_username` if an older backend omits the new field. Names are plain text and are not unique identity keys.

## Authorization and consistency

New roots and replies require current run access and an active project team. Eligible participants are platform operators, current team members with the exact configured assignee/reviewer role, and current team members who already own a reviewer slot. Discussion is available in all open approval decision phases, including before review and after a personal verdict. `permissions.can_comment` is independent of `can_review_decide`.

Only an explicit reviewer verdict can claim a free slot. Existing owners, immutable verdicts, reviewer version checks and competing-verdict protection remain in effect. Discussion changes neither gate/cycle/slot versions nor slot ownership. Human takeover and closed gates do not accept new discussion.

A successful receipt replays its saved message acknowledgment after rechecking current run access, even after role changes, benchmark mode changes, finalization or closure. The derived response field `author_display_name` is resolved after replay and can differ after a profile rename; stored receipts and message data are not rewritten. A changed payload or root with the same actor/request key returns `409`; receipts are scoped by gate, operation and actor. Empty bodies or malformed/mismatched keys return `400`. Missing roots or roots belonging to another gate return `404`; unavailable run access follows the existing `403` mutation policy.

New writes enforce the benchmark human-write policy and hold the shared gate finalization lock in the same transaction as the message and receipt. Finalization takes the exclusive gate lock before reading discussions: every accepted message is included in Rework; a new write after the reservation returns `409`. Automatic and assignee Rework use the same deterministic builder. The assignee instruction is separately labelled, while roots and replies are attributed quoted evidence with message/root IDs, role and time; code context comes from the root. General roots are labelled as general discussion and quote their body and replies without file, revision, range or selected-text metadata. Approve retains history without forwarding it as a Rework instruction.

The final gate step summary's `rework_instruction` also includes the initial assignee decision comment, every completed reviewer's decision comment and any final assignee decision comment. After disagreement it retains the initial rework instruction as historical context. Decision sections identify the stage, saved author login, role and verdict; the current assignee instruction remains the task, and earlier instructions and comments are quoted evidence. Unanimous finalization includes the initial decision once. The separate `comment`, cycle payload and slot `decision_comment` fields remain unchanged. Target AI or command instructions can consume all feedback with `${(step["review-node"].rework_instruction)!""}`; the field is not injected automatically. Recovery reuses the saved finalization text, and existing closed gates or pending frozen intents are not backfilled. This aggregation requires no schema migration.

Liquibase migration `104-gate-discussion-replies.sql` adds a separate reply table with a composite root/gate foreign key. Deleting roots during run purge cascades to replies. Existing roots require no backfill and return empty reply arrays. Deploy the additive backend before the frontend; retain reply data on a frontend rollback.

Liquibase migration `105-gate-general-discussions.sql` makes the ten root context columns nullable and replaces the code-side constraint with an all-or-none context CHECK, retaining BASE/HEAD validation for complete code roots. Explicit non-null checks prevent partial rows from bypassing SQL CHECK through unknown/null semantics. Existing code roots and replies retain their data without backfill. Deploy migration 105 and restart the backend before submitting general comments. Retain nullable columns and general rows when rolling back the frontend.

## Role status header names

Review GET and successful start/review-decision responses also include `cycle.initiated_by_display_name` and `slots[].reviewer_display_name`. These names come from current profiles by the saved participant ids; missing or blank profiles fall back to each saved username. Unclaimed slots have `reviewer_display_name: null`. The role tags, status icon accessible labels and tooltips use these names. The existing polling and reopening closed history refresh renamed participants. Saved cycle/slot decisions, attribution and command receipts are unchanged; an exact replay projects current names after checking access.
