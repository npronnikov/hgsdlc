# Run launch attachments verification plan

**Goal:** Confirm and complete durable upload storage for user-created Runs in the worker lab and document its full lifecycle.

**Architecture:** Keep the existing `run_launch_input(run_id, files_json)` table. Validate inputs in memory on ingress, commit original bytes with Run creation, then materialize them on the assigned worker using the existing converter and `.hgsdlc/user_ctx/` paths. Retention keeps inputs for retained Runs; purge cascades DB rows and uses owner-local filesystem deletion tickets.

**Scope:** Worker lab runtime, its disposable integration harness, both execution HTML specifications, and the saved impact audit. Preserve unrelated workspace changes and existing lab data. Do not save screenshots.

- [x] Prove validation, atomic commit, cross-pod retries, and recovery before workspace creation with integration tests.
- [x] Add missing ingress validation without writing uploads to the API filesystem.
- [x] Expose attachment names, original byte counts, and SHA-256 in lab observations without exposing payloads.
- [x] Verify owner-filtered retention, button purge/dry-run, protected Runs, and reset with actual attachments.
- [x] Update both representations of each HTML spec, schema notes, verification evidence, and audit coverage.
- [x] Validate the saved HTML and refresh idle lab processes if their runtime changed.
