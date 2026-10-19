# Proposal

## Why

Discussion cards expose revision metadata and separate navigation buttons, making the code and conversation harder to scan. Participants also need to discuss the gate as a whole without inventing a file selection.

## What Changes

- Present saved code as a distinct code block and hide raw BASE/HEAD revision rows.
- Make the file path and range an accessible link that opens the file and highlights only matching saved context.
- Add persisted general comment threads, with the same replies, authorization, retries and finalization boundary as code comments.
- Add an inline general-comment composer at the end of the discussion list and retain drafts through navigation, collapse and failed requests.
- Keep general discussions visible under selected-file filtering.
- Use one headerless status/action row with saved usernames; remove the review-details button, drawer and local state.
- Show the saved assignee and reviewer roles in that row before review starts, with active/pending clocks and no invented users or slots.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `gate-review-comments`: support context-free general roots and improve discussion presentation/navigation.
- `human-approval-role-review`: use a headerless attributed status/action row, preview the saved approval route and remove the review-details flow.

## Impact

Additive API behavior and migration after 104; existing code-comment requests remain compatible. Changes affect comment validation/storage/mapping, Rework context, React discussion types/hook/UI, product documentation and browser acceptance. This builds on the implemented `add-gate-discussion-panel` change and its independent discussion permissions.
