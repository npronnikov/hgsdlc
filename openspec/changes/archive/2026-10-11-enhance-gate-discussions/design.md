# Design

## Context

The implemented discussion panel supports persisted code roots and flat replies. The root command, entity and database currently require file context, the REST mapper assumes a non-null range, and Rework assumes every root has selected code. This change extends the implemented independent discussion policy from `add-gate-discussion-panel`.

## Goals / Non-Goals

Keep code-root compatibility, immutable roots/replies, slot-independent discussion authorization, idempotency and the existing finalization lock. No edit/delete/resolve, markdown editor or syntax-highlighting dependency is introduced.

## Decisions

- Reuse POST/GET review-comments and replies for general roots. POST containing only `body` and `client_request_id` creates a general root. Code context must be either wholly absent/null or complete and validated. No sentinel paths, SHAs, ranges or snippets.
- Add read-only `context_type: CODE | GENERAL` to root responses, inferred from the validated stored context. GENERAL responses contain null context fields and `range: null`; CODE fields remain unchanged. No command-signature or extra kind column is needed.
- Migration 105 drops NOT NULL on root context columns and adds an all-or-none context CHECK. Existing roots remain complete code roots. General validation still rejects blank bodies and bypasses Git/file lookups only when every context field is absent.
- General roots share discussion policy, request receipts, shared gate lock, ordering and reply linkage. Rework quotes general messages and replies with attribution and IDs, labelled as general discussion without fabricated file metadata.
- Show roots as a compact conversation with author/role/time header, clear body/replies and a styled `pre > code` snippet. Hide raw BASE/HEAD rows in the discussion and inline-comment modal; preserve their stored values.
- The file/range anchor invokes existing repository/path navigation and exact-context matching; historical snippets remain when highlighting is unsafe. Remove duplicate Open file/Show selection buttons. Link accessibility includes keyboard activation.
- Place the inline general composer after all visible discussion threads and replies in the panel scroll flow; long lists require scrolling to the bottom. Drafts and errors belong to the gate hook so collapse/navigation/filter cannot clear them. Successful general submission returns the filter to All so the saved root is visible. Uncertain retries reuse the original request and never create a duplicate or steal another draft. Closed gates retain drafts disabled and permit only exact uncertain replay.

- Present the review summary as a single headerless status/action row. Remove the review-details button, drawer, local open state and detail-only rendering. Initial verdicts show the saved review initiator username; reviewer statuses show their saved slot username. Pending unclaimed roles have no fabricated actor. Status icons and tooltips include attribution; immutable decision confirmation and error/retry recovery remain available.
- Before the review cycle starts, replace the initial assignee phase label with the same role chips: assignee with a blue active clock, then configured reviewer roles with gray pending clocks in saved order. Read planned roles from the existing gate payload populated from the launch snapshot, independent of the viewer's action permissions. This preview creates no slots or claims and assigns no usernames. After start, persisted verdicts and slots remain authoritative; without reviewers only the assignee chip is shown.

## Risks / Trade-offs

- Nullable context could mask broken code roots → service validation plus all-or-none database constraint, explicit response discriminator and frontend guards.
- General comments under a selected-file filter could appear lost → always retain general roots, even without a selected file, and restrict only code roots to the selected repository/file. Preserve the existing reset to All after successful general submission.
- Existing root retry state could be shared accidentally → preserve typed pending payload origin and clear only the acknowledged matching draft; verify inline/general isolation.
- File revisions can change → reuse existing exact-context navigation instead of weakening SHA/side/range/text checks.

## Migration Plan

Apply migration 105 after 104, then deploy the frontend. Backend must restart before live general comments are used. Existing code roots and replies need no backfill. Retain nullable columns/general rows on frontend rollback; do not roll the schema backward while general roots exist.
