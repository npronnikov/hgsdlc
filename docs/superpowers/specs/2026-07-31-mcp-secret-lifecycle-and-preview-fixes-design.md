# MCP Secret Lifecycle and Preview Fixes Design

## Goal

Fix four MCP settings regressions without changing the accepted destructive
delete semantics:

- rotating a credential must create a new secret version without violating a
  database constraint;
- a run whose snapshot references a deleted or otherwise unavailable secret
  must fail before MCP configuration is materialized or the agent is started;
- generated process-environment names for HTTP MCP credentials must not alias
  distinct stored secrets;
- editing the default JSON preview must not clear the server canonical name or
  description in the constructor form.

## Existing Behavior and Root Causes

Run creation already stores an immutable, secret-free MCP snapshot in
`runs.mcp_snapshot_json`. The snapshot contains MCP settings, node bindings,
and `secret_id` references, while the secret values remain in
`mcp_server_secrets`.

The regressions have four independent causes:

1. `McpSettingsService` correctly creates a fresh secret record when an inline
   secret value replaces an existing value, but migration 088 declares
   `(server_id, binding_key)` unique. The second version therefore fails at
   flush time.
2. Server deletion intentionally removes its secrets, both explicitly in the
   service and through `ON DELETE CASCADE`. Runtime secret resolution currently
   converts a missing or malformed `secret_id` into `Optional.empty()` and then
   silently omits the corresponding environment value.
3. HTTP bearer and secret-header environment names normalize punctuation to
   underscores. Distinct canonical names such as `foo-bar` and `foo_bar`
   therefore generate the same process variable.
4. The frontend2 JSON-preview handler maps `{ config: parsed }` to complete form
   values. The mapper supplies empty defaults for metadata fields, and
   `setFieldsValue` overwrites the populated `canonical_name` and `description`.

## Chosen Design

### Append-only secret versions while a server exists

Remove the unique index on `(server_id, binding_key)` in a new Liquibase
migration. Do not update a secret record in place: an update with a new inline
value creates a new UUID and points the current server configuration at it.
Older run snapshots continue to resolve their original UUID.

Old versions remain attached to the server and are removed when the server is
deleted. The existing foreign key and cascade semantics stay in place. Removing
a secret binding from the current configuration also does not delete its older
records, because run snapshots may still reference them.

### Destructive delete with fail-fast runtime behavior

Server deletion is allowed even when runs reference its secrets. This is an
explicit product decision: those runs may no longer retry or resume
successfully.

Before rendering or writing MCP configuration files, the workspace
materializer resolves every secret referenced by the selected node's MCP
settings. A secret node with a missing ID, malformed UUID, or absent repository
record raises a validation error that identifies the MCP server and binding but
never includes a secret value. No MCP config file is written and the agent is
not started. `AiNodeExecutionService` converts MCP materialization validation
errors into a non-validation `NodeFailureException` with error code
`MCP_CONFIG_MATERIALIZATION_FAILED`; the existing node/run failure path records
the failure without misclassifying it as checkpoint creation.

This replaces the unsafe partial launch, where MCP was started with an omitted
credential, with deterministic failure.

### Collision-free runtime environment names

Persisted secret references use the secret UUID as their process-environment
identity:

```text
MCP_SECRET_<32 uppercase UUID hex characters>
```

The UUID is the primary key of the credential version, so two distinct stored
credentials cannot share the generated environment name. Bearer-token and
secret-header renderers and `McpWorkspaceMaterializer` use the same utility and
the same secret node, ensuring the rendered placeholder matches the populated
process environment.

Agent preview can receive an unsaved inline secret without a `secret_id`.
Because preview is non-executable, it uses a deterministic SHA-256 identifier
over the exact server name and binding key. This avoids the lossy punctuation
normalization in preview output without deriving any identifier from the secret
value.

User-specified STDIO child environment keys are not renamed: they are part of
the MCP server contract. This fix applies to generated HTTP bearer/header
process variables, which are the variables affected by canonical-name
normalization.

### Preserve form metadata during JSON edits

When valid default-preview JSON is entered, capture the current
`canonical_name` and `description`, map only the parsed MCP configuration into
constructor fields, and merge the captured metadata back before calling
`setFieldsValue`. Invalid JSON continues to leave the form untouched and show
the existing validation message.

Agent-specific previews remain read-only and are not part of this synchronization
path.

## Data Flow

### Rotation

1. The update request carries a new inline secret value.
2. Validation succeeds against the structured configuration.
3. Sanitization creates a new secret UUID and removes the inline value.
4. The new secret row is inserted even when an older row has the same server and
   binding key.
5. The current server configuration references the new UUID; existing run
   snapshots still reference and resolve the old UUID.

### Retry or resume after server deletion

1. Runtime reads the existing `mcp_snapshot_json`.
2. It collects secret references for the selected MCP servers.
3. Resolution of a cascaded-away secret returns no value.
4. Materialization raises a validation error before renderer output is written.
5. AI-node execution maps the error to
   `MCP_CONFIG_MATERIALIZATION_FAILED`, and execution records the failed
   run/node through its existing error handling.

### HTTP credential injection

1. Renderer reads the stored `secret_id` and emits the UUID-derived environment
   variable name in the agent configuration.
2. Materializer resolves the same UUID from the secret repository.
3. Materializer populates the identical UUID-derived process variable with the
   secret value.
4. Different secret UUIDs remain isolated even when their server or header
   names normalize to the same text.

## Database Migration

Add migration `089-mcp-secret-history.sql` and include it after migration 088.
The migration drops `ux_mcp_server_secrets_server_binding`. It does not change
the primary key, foreign key, nullability, or cascade behavior.

The migration must work for both PostgreSQL and the H2 PostgreSQL-compatible
test profile.

## Error Handling and Security

- Never write expanded secret values to settings, snapshots, rendered files,
  logs, audit metadata, or exception messages.
- Treat every unresolved structured secret as fatal; do not produce a partial
  environment.
- Resolve all selected secrets before writing renderer output to prevent
  misleading artifacts after failure.
- Report materialization failures through the MCP-specific node error code
  `MCP_CONFIG_MATERIALIZATION_FAILED`, not the checkpoint error path.
- Keep optimistic locking behavior unchanged for settings updates and deletes.
- Keep server deletion destructive and explicit; no orphan-secret retention or
  deletion guard is introduced.

## Tests

Backend regression coverage:

- rotating the same binding creates a new `secret_id`, preserves the old row,
  and stores the new value under the new row;
- the migrated database accepts multiple rows with the same server and binding
  key;
- missing, malformed, and unknown snapshot secret IDs fail materialization
  before any config file is written;
- AI-node execution maps a materializer validation failure to
  `MCP_CONFIG_MATERIALIZATION_FAILED`;
- two HTTP servers named `foo-bar` and `foo_bar` with distinct secret IDs yield
  distinct environment keys and retain their own credential values;
- renderer placeholders and materialized environment keys use the same
  UUID-derived name.

Frontend2 regression coverage:

- editing valid default-preview JSON while editing an existing server updates
  configuration fields but preserves `canonical_name` and `description`;
- existing invalid-JSON behavior and structured-config submission remain
  covered.

Verification runs the focused backend and frontend2 tests first, followed by
the full backend test suite and frontend2 test, typecheck, lint, and production
build commands.

## Rejected Alternatives

- Retain orphan secrets after deleting a server: preserves retry/resume but
  contradicts the accepted destructive-delete behavior and requires a separate
  retention/garbage-collection lifecycle.
- Block server deletion while any run snapshot references its secrets: protects
  run availability but changes delete semantics and requires snapshot-reference
  indexing or expensive snapshot scans.
- Update a secret row in place during rotation: avoids the unique-index failure
  but silently changes credentials for existing immutable run snapshots.
