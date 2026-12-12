# Preflight for the Run column cleanup

Run `psql -X -v ON_ERROR_STOP=1 -f backend/standalone/src/main/resources/db/maintenance/audit-run-execution-column-cleanup.sql` against an isolated PostgreSQL 16 copy before the upgrade. The query reports categorised Run IDs and counts. Compare these with the saved workspace and historical evidence while the former schema is still accessible.

| Column | Historical writes | Evidence to retain |
| --- | --- | --- |
| `runs.context_root_dir` | Declared in changeset 017. The runtime has no mapping or reader for the column. | `workspace_root`, `context_file_manifest_json`, attachments under `.hgsdlc/user_ctx` and the materialised `.hgsdlc/context` manifest. For a populated legacy path, confirm the manifest resolves to the same files before discarding it. |
| `runs.base_head_sha` | Changeset 065 created the nullable column. Checkout mirrored the first binding in `selection_order, alias` order. Benchmark candidate preparation mirrored the first selected alias in the historical benchmark configuration. | Per-alias `run_repositories.base_head_sha`, checkout audit, and the benchmark source manifest. Verify the alias independently of the mirrored branch. |
| `runs.skip_gates` | Changeset 041 added the flag with default false. Changeset 058 used it once to initialise `gate_mode`. | `gate_mode` determines runtime Gate behaviour. The old analytics also treated `REQUIRE_ALL_GATES` with flag true as bypassed. Resolve such conflicts before upgrading. |

Changesets 077 and 078 introduced bindings and selection order without backfilling existing Runs. The launch snapshot from 095 can also be absent. Recover missing bindings only from verified historical alias, URL, target branch, work branch, order and publication evidence. The current project configuration and a workspace's current Git HEAD can both differ from the original values. A Run predating bindings can have neither a binding nor a saved SHA. The legacy primary path for it is still `<runRoot>/main`.

Creation through the Run API, schedules and benchmark uses the same Run lifecycle and stores bindings with the Run. Checkout and benchmark pin each alias. The Run API retains `repositories[].base_head_sha`. Review and takeover SHAs and benchmark snapshot SHAs have their own meanings and remain in their current payloads. The frontend and CLI keep their existing API contracts.

Changeset 137 transfers a missing first-alias SHA only when checkout evidence or the benchmark manifest confirms both the alias and the SHA. Existing bindings and nonempty SHAs stay in place. Resolve a reported conflict in a verified copy before applying the same repair in the maintenance window. The diagnostic identifies the Run and category. Keep the old writers stopped throughout migration. Keep a pre-upgrade backup and verify that it can be restored before upgrading a shared instance.
