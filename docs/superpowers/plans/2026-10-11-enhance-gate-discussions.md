# Enhance gate discussions implementation plan

Authoritative spec: `openspec/changes/enhance-gate-discussions/specs/gate-review-comments/spec.md`; technical decisions: adjacent `design.md`. User requested implementation directly. Existing discussion and approval-label work is dirty in this shared workspace and must be preserved. Keep the running local frontend usable. No commits, branch operations or live comments/verdict submissions.

## Global Constraints

- Reuse the existing comment/reply endpoints and discussion policy; discussion never claims a slot.
- POST body plus client_request_id with every context field absent/null creates a GENERAL root; any partial code context is invalid. CODE roots retain complete validation.
- GET/POST responses add context_type CODE/GENERAL; GENERAL fields and range are null. Existing code clients remain compatible.
- Migration105 makes context all-or-none; existing roots/replies retain data. No fabricated file context.
- Existing idempotency, current-access checks, immutable replies and shared finalization boundary apply to general roots. Rework quotes general messages without file metadata or null placeholders.
- Show saved code in pre/code blocks; hide BASE/HEAD metadata rows. File/range is an accessible anchor invoking existing exact-context navigation. Historical snippets remain safe.
- General composer is inline in Discussions. Drafts survive file/filter/collapse/error; successful general save selects All. General/inline drafts and uncertain retries stay isolated. Closed gates retain drafts disabled and exact uncertain replay.
- Preserve reviewer confirmation, status icons, responsive panels and all existing user changes. No edit/delete/resolve, new runtime dependency or markdown editor.

## Tasks

1. Backend: implement OpenSpec tasks1.1/1.2 with focused meaningful regression tests and API documentation. Owner backend/src/** and docs/gate-discussions-api.md. Run focused tests; root runs the full backend suite after integration.
2. Frontend: implement tasks2.1/2.2 with focused meaningful hook/UI/integration tests and ru/en product docs. Owner frontend/src/** and docs/product/product-{ru,en}/capabilities/human-gates/gate-processing.md. Run covering tests/typecheck/build; root runs full frontend suite and rebuilds product docs.
3. Browser integration: root updates e2e fixture/general scenarios/path links and verifies existing+new desktop/narrow/compact/fullscreen interactions; screenshots under the new change. Root owns e2e/**, docs/index.html, OpenSpec and final verification.

Tasks1/2 can proceed independently using the fixed contract. Review each task's actual incremental diff, then review cross-layer integration. Checkboxes in the OpenSpec tasks file are the deliverable tracking record. Use a separate SDD workspace for this plan; leave previous ledgers intact.
