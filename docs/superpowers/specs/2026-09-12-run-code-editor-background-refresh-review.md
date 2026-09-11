# Run Code Editor: background refresh review

These clarifications supplement the Run Code Editor Background Refresh design
dated 2026-09-11.

- Poll only during running, every ten seconds. When running ends, ignore results
  of automatic requests already in flight; transport cancellation is not required.
  Human Gate keeps explicit refreshes through the existing refreshKey.
- Coalesce refreshes received during a background request into one follow-up
  request after completion. This also preserves explicit Human Gate refreshes,
  which have no later automatic tick. Explicit file navigation still takes
  precedence through requestRef; ticks during that navigation are skipped.
- Initial changes loading belongs to the selected data source, not to polling.
  Stopping polling does not restart or discard that initial request. Selecting
  another data source still loads its list with polling disabled.
- Stable run/gate source keys distinguish adapter recreation from navigation.
  Changing that key resets the selected view and drafts and invalidates pending
  reads and Save callbacks; recreating the same source preserves its state.
- Never apply a background view response if editing started after dispatch,
  including after a subsequent save or revert. Preserve the entire original view,
  including its hash used for optimistic locking. Skip refresh of dirty diffs too.
- For diff responses without a hash, compare the freshly loaded file content
  with the displayed base content before using its hash for save. If content
  differs or cannot be verified, retain the draft and report a conflict.
- Capture base content and hash with the first edit of each draft, and keep
  them across file reopens. Save clears only the submitted draft revision.
  Edits made during save remain dirty, using the successfully saved content
  and hash as their new base. Revert discards the draft's base as well.
- Read-only mode disables editing but keeps an existing draft visible and excludes
  it from background refreshes.
- Keep the last successful changes list and summary after a refresh failure.
- Restore Monaco state only while the corresponding editor is rendered. Binary,
  deleted, too-large, empty and patch placeholders must not restore a disposed
  editor. Preserve scroll, cursor and selection for updates to the same editor.
- Text previews consume available workbench content, including updated diff
  modified_content, without another request or a loading transition. Standalone
  previews retain their existing loading fallback; image loading is unchanged.
- Pause automatic refresh while the document is hidden, ignoring pending automatic
  responses. Resume the ten-second interval when it becomes visible again.
- Identical file/diff responses do not advance viewVersion or restore Monaco state.

Validation covers pending edits and original hash, slow requests, disabling
polling, failed changes refresh, editor-to-placeholder transitions, live text
preview, and the Workbench → FileEditorPane → DiffViewer path with a Monaco
contract fake. The fake models controlled-value viewport resets and disposal;
it does not replace browser verification against real Monaco.

Browser smoke check (2026-09-12): local headless Chromium with installed Monaco
0.56.0 and the real Workbench → FileEditorPane → DiffViewer chain, using an in-memory
data source. Source and Diff both retained the editor ID, a selection spanning
lines 40–42, and scrollTop=700 after content refresh and asynchronous diff settling.
This checks the editor integration, not the authenticated application/API workflow.
