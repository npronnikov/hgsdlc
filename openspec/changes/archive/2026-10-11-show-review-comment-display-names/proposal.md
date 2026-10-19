# Proposal

## Why

Review discussions display `author_username`, although administrators edit the separate user profile field `displayName`. Users therefore continue to see a login after an administrator changes the author's display name, including on newly posted comments.

## What Changes

- Show current profile display names for the initial decision author and each claimed reviewer in the role status header, including tooltips and closed history.

- Show the author's current profile display name on code comments, general comments and their replies in the review discussion panel.
- Resolve names by the persisted `author_user_id` when returning discussion data, so existing messages reflect subsequent profile renames on the next successful refresh or reopening, including closed-gate history.
- Add `author_display_name` to root and reply responses while retaining the saved `author_username` and identity metadata. Use the saved username when the author no longer exists or has no usable display name.
- Resolve display names on successful creation and exact replay responses as well as reads; keep persisted message data and request receipts immutable.
- Ensure refreshed names replace stale locally acknowledged message metadata without dropping messages, replies or drafts.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `gate-review-comments`: present current author display names in root/reply responses and discussion headers, with historical fallback and refresh/replay behavior.

## Impact

Backend discussion result projection, review use-case return types, REST mapping and a batch user lookup through the auth repository port; frontend discussion types, headers, fixtures and refresh merging; focused backend/frontend tests, browser acceptance and discussion API documentation. No new dependency or database migration is required. Role status chips use derived current names while saved decision attribution remains immutable. Rework instruction attribution remains outside this change.
