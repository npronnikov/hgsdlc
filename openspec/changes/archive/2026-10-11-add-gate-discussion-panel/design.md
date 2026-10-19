# Design

## Context

See proposal.md. Existing gate comment receipts and shared finalization locks already provide transactional idempotency and a consistent finalization boundary. Existing slot claiming is coupled to comment creation. The full review history sits above a flex workbench and can consume its entire height.

## Goals / Non-Goals

Keep saved roots and prior slot ownership intact. Reuse run authorization, receipt handling and finalization guards. Flat immutable replies only; no resolve/edit/delete/notifications.

## Decisions

- Store replies in a separate table referencing root comments with cascade deletion. GET roots adds ordered replies; POST /review-comments/{commentId}/replies accepts body and client_request_id. Root context remains immutable and independently readable without workspace.
- Use a shared discussion policy for configured assignee/reviewer roles, operators and existing slot owners with current run access. Discussion is permitted in every open phase, including after a personal verdict. Preserve role/version fields on old root commands for compatibility but do not use them to claim slots or restrict discussion. Verdict authorization/versioning remains separate.
- Reply writes use the same gate shared lock and receipt transaction as roots; finalization exclusively locks the gate before collecting all roots and replies. Preserve idempotent replay after closure while rechecking current authorization.
- Keep compact review summary and actions above a bounded workbench; move detailed history into a drawer. Place discussion panel beside code with resize/collapse and separate scrolling. On narrow screens show only one auxiliary pane; preserve selected file and drafts when toggling.
- Navigate by repository/path first, then highlight only exact SHA/side/range context. Preserve historical snippets when file/context is unavailable.
- Scope reply drafts by gate and root. Retain text on navigation, collapse and failure; retries reuse request ids only for unchanged payloads.
- Rework includes attributed roots and replies in stable order with message/root references, separately labelled from the assignee instruction.

## Risks / Trade-offs

- Broader discussion permissions → require active account, current run/team access and configured role or existing ownership on every write; no broader verdict rights.
- Existing claimed slots → retain owner and decisions without data rewrite.
- Large histories → independent scrolling; batching replies avoids per-root queries.
- Concurrent finalization → share existing gate locking and receipt protocols, cover races and closed-gate behavior in tests.

## Migration Plan

Apply additive Liquibase reply table after existing role review migrations. Existing comments need no backfill; they are roots with empty reply arrays. Deploy backend additive API then frontend. Roll back frontend independently; retain reply data on backend rollback.
