# AI-node MCP Configuration Design

**Date:** 2026-07-20
**Status:** Approved design

## Summary

Add global MCP server settings and let each AI node select the exact servers it
needs through `mcp_refs`. At run launch, HGD resolves every reference, records
non-blocking warnings for references it cannot satisfy, and snapshots the
resolved configuration. Before each AI-node invocation, runtime materializes
only that node's selected MCP servers in the native configuration format of
Claude Code, Qwen Code, GigaCode, or Codex.

The primary outcome is context isolation: an MCP definition may be globally
reusable without becoming globally active. An AI node with no `mcp_refs` starts
with no user-configured MCP tools.

## Goals

- Configure reusable MCP connections globally.
- Reference MCP servers from individual AI nodes through `mcp_refs`.
- Keep MCP servers and tool descriptions out of AI-node context unless the node
  explicitly references them.
- Support all current coding agents: `claude`, `qwen`, `gigacode`, and `codex`.
- Warn, but do not block a run, when an MCP reference cannot be resolved.
- Keep already-started runs stable when administrators later edit MCP settings.
- Avoid storing or logging expanded credential values.

## Non-goals

- Probing or health-checking MCP endpoints before a run starts.
- Guaranteeing that a resolved MCP server remains reachable during execution.
- Adding MCP configuration to command or gate nodes.
- Versioning MCP settings as catalog artifacts or publishing them through the
  Flow/Skill/Subagent publication process.
- Project-scoped MCP settings or overrides.
- Supporting provider-specific transports outside the common first-version
  subset of STDIO and streamable HTTP.
- Adding per-tool filtering in the first version. Node-level server selection is
  the context-reduction boundary.
- Storing OAuth tokens, API keys, passwords, or other expanded secret values in
  HGD.

## Selected Approach

Use one HGD-owned global settings registry:

1. Global settings define reusable MCP connections.
2. AI nodes contain only `mcp_refs` names.
3. The run launch process resolves and snapshots the enabled global entries.
4. Agent-specific renderers create an exact node-scoped native configuration.

This is intentionally different from placing MCP servers directly in the
existing runtime agent settings JSON. Runtime agent settings are materialized
for every AI node, which would expose every configured MCP tool to nodes that do
not need it.

This approach was selected over:

1. **Global settings with project overrides.** Overrides add storage, API,
   authorization, UI, and resolution complexity that is not required for the
   current use case.
2. **Project-only settings.** This duplicates common connections and makes
   fleet-wide maintenance expensive.
3. **Inline MCP definitions in Flow YAML.** This makes a Flow self-contained but
   duplicates configuration, couples reusable Flows to environments, and risks
   embedding credentials in catalog content.

## Terminology

- **MCP setting**: one HGD-owned connection definition identified by
  `canonical_name`.
- **Global setting**: an MCP setting available for reference from any Flow.
- **Effective registry**: the enabled, valid entries in the global registry.
- **Resolved ref**: an AI-node `mcp_refs` entry that maps to an enabled, valid,
  compatible effective setting whose required environment variables exist.
- **Run snapshot**: the immutable, secret-free MCP definitions and node bindings
  captured when a run starts.

## Enable and Selection Semantics

Resolution is deterministic:

```text
global settings
    -> remove records whose enabled=false
    -> select names listed in each AI node's mcp_refs
```

Rules:

- A disabled global record is not part of the effective registry.
- Duplicate names in one node's `mcp_refs` are de-duplicated while preserving
  first occurrence order.
- Name matching uses the normalized canonical name and is case-insensitive at
  input boundaries.

## Data Model

### MCP settings

Add an `mcp_server_settings` table and a corresponding domain entity with these
conceptual fields:

| Field | Purpose |
|---|---|
| `id` | UUID primary key |
| `canonical_name` | Stable key used by `mcp_refs` |
| `description` | Human-readable purpose |
| `enabled` | Whether the definition is available for resolution |
| `transport` | `STDIO` or `HTTP` |
| `config_json` | Canonical, provider-neutral connection configuration |
| `required_env_json` | Derived required environment variable names |
| `created_by`, `created_at` | Creation audit fields |
| `updated_by`, `updated_at` | Update audit fields |
| `resource_version` | Optimistic locking |

Database constraints enforce:

- one record per normalized `canonical_name`.

`canonical_name` uses a conservative portable format such as
`[a-z0-9][a-z0-9._-]*`. MCP refs are names rather than versioned catalog IDs;
run snapshots provide execution reproducibility.

### Canonical connection configuration

The first version supports the common configuration subset that all four
agents can render.

STDIO example:

```json
{
  "command": "npx",
  "args": ["-y", "@modelcontextprotocol/server-github"],
  "cwd": "${PROJECT_ROOT}",
  "env_vars": ["GITHUB_TOKEN"],
  "env": {
    "LOG_LEVEL": "info"
  }
}
```

HTTP example:

```json
{
  "url": "https://mcp.example.test/mcp",
  "bearer_token_env_var": "MCP_API_TOKEN",
  "static_headers": {
    "X-Region": "eu"
  },
  "env_headers": {
    "X-Tenant": "MCP_TENANT"
  }
}
```

Validation requires the fields appropriate to the selected transport and
rejects unknown top-level fields. `env_vars`, `bearer_token_env_var`, and
`env_headers` contain environment-variable names, never their values. `env`
and `static_headers` are limited to non-secret literal settings. The only path
placeholder in the first version is `${PROJECT_ROOT}`. The required
environment-variable list is derived from these environment references and
stored for efficient launch validation. Expanded values are never persisted.

### Run snapshot

Add a secret-free `mcp_snapshot_json` field to `runs`. Its versioned payload
contains:

- the resolved canonical settings needed by the run;
- AI-node-to-MCP-name bindings;
- unresolved-reference warnings;
- snapshot schema version and creation time.

It contains placeholders and required variable names, not expanded environment
values. A run always uses this snapshot, so later global edits do not change
retry, rework, or resumed-node behavior.

## Flow Contract

Add optional `mcp_refs` to AI nodes:

```yaml
nodes:
  - id: implement
    type: ai
    routing_type: static
    execution_context: []
    mcp_refs:
      - gitverse
      - architecture-docs
```

Contract changes include:

- `NodeModel.mcpRefs` mapped from `mcp_refs`;
- `node-ai.schema.json` accepts an array of non-empty strings;
- backend and frontend validators reject non-empty `mcp_refs` on non-AI nodes;
- Flow YAML parsing, writing, copying, package editing, and frontend
  serialization preserve the list;
- execution trace payloads include `mcp_refs` and the resolved/skipped names.

The AI-node control is a multi-value tag selector populated from global MCP
settings. It still preserves temporarily unknown names so deleting or disabling
a global setting does not silently rewrite existing Flow YAML. Definitive
resolution happens at run launch.

## Backend Components

### Settings management

Add a focused MCP settings application boundary with query and command ports.
It owns:

- global CRUD;
- normalization and configuration validation;
- authorization;
- optimistic locking;
- enabled/disabled registry projection.

All writes require administrator permission.

### Effective settings resolver

`McpSettingsResolver` loads the global settings and returns:

- the effective active registry used for resolution;
- disabled-entry diagnostics used by Global Settings UI and launch warnings.

This component is provider-neutral and does not write workspace files.

### Launch validation and snapshot

`McpRunSnapshotService` is invoked inside the run creation workflow after the
Flow snapshot is known. For every AI node it:

1. normalizes and de-duplicates `mcp_refs`;
2. resolves each name against the effective registry;
3. asks the selected agent renderer whether the transport/config is supported;
4. checks required environment-variable presence without reading values into
   the result;
5. stores resolved definitions and warnings in `mcp_snapshot_json`;
6. appends one summary audit event and detailed warning events.

Warnings never block run creation.

### Agent MCP renderer

Introduce a provider boundary such as `AgentMcpConfigRenderer` with separate
implementations for Claude, Qwen, GigaCode, and Codex. Each renderer:

- declares the coding agent it supports;
- validates that the canonical config can be represented;
- renders only the resolved settings selected by the current AI node;
- shapes provider-specific CLI arguments when necessary;
- renders an explicit empty configuration when no refs resolve.

Qwen and GigaCode start with compatible JSON output but remain separate
implementations so either CLI can evolve without branching throughout runtime
code.

`McpWorkspaceMaterializer` coordinates the selected renderer with the existing
agent-settings materialization and quarantine/restore lifecycle. The generic
execution service does not contain provider-specific JSON or TOML rules.

## Agent-specific Materialization

### Claude Code

- Render a node-execution-local JSON file containing exactly the selected
  `mcpServers`.
- Add `--mcp-config <path> --strict-mcp-config` to the invocation.
- An empty node renders `{ "mcpServers": {} }` and still uses strict mode.
- Existing repository `.mcp.json`, local/user MCP entries, and connectors do
  not enter the invocation's MCP set.

### Qwen Code

- Merge the selected `mcpServers` into the runtime-owned
  `.qwen/settings.json`.
- Render `mcp.allowed` as the exact selected name list; an empty node uses an
  empty allowlist.
- Use the CLI allowed-server option when supported by the deployed Qwen
  version, because command-line precedence provides the strongest filtering.
- Keep the existing non-MCP runtime settings intact.

### GigaCode

- Render `.gigacode/settings.json` through its dedicated renderer using the
  Qwen-compatible configuration contract already assumed by this codebase.
- Render the exact server allowlist, including an explicit empty allowlist.
- Verify the supported deployment CLI version with renderer contract tests;
  format divergence is isolated to this renderer.

### Codex

- Render project-scoped `.codex/config.toml` containing exactly the selected
  `[mcp_servers.<name>]` tables.
- Add `--ignore-user-config` to `codex exec` so `$CODEX_HOME/config.toml` MCP
  servers are not inherited while Codex authentication continues to use
  `CODEX_HOME`.
- The existing project `.codex` directory is quarantined before runtime files
  are written and restored afterward.
- An empty node renders a valid config without MCP server tables.

Administrator-enforced system configuration remains outside the runtime's
ownership. Supported HGD runtime environments must not inject additional
system-level MCP servers if strict zero-MCP isolation is required.

## Runtime Data Flow

### Starting a run

1. The existing launch workflow resolves and snapshots the Flow.
2. `McpSettingsResolver` builds the enabled global MCP registry.
3. `McpRunSnapshotService` validates every AI-node ref.
4. Resolved configs, node bindings, and warnings are stored atomically with the
   run.
5. The launch response includes warnings and the run starts normally.

### Executing an AI node

1. Runtime reads the immutable run MCP snapshot.
2. It selects only the current node's resolved refs.
3. The coding-agent renderer creates an exact native config.
4. Existing quarantine hides repository-owned agent configuration.
5. Runtime invokes the coding agent with strict filtering or an exact allowlist.
6. Audit records names, sources, and paths, never expanded config values.
7. Existing restore logic deletes runtime-owned files and restores the
   repository view in `finally`.

### Retry, revisit, and resume

Retry and revisit use the original run snapshot. A configuration edit made
after launch does not alter the node's MCP set. A resumed agent process receives
the same rendered MCP set as the node invocation being resumed.

## Warning and Failure Semantics

Launch validation produces structured warnings with node ID, MCP ref, stable
code, and a safe message:

| Code | Meaning |
|---|---|
| `MCP_REF_NOT_FOUND` | No global record has the name |
| `MCP_REF_DISABLED` | The global record is disabled |
| `MCP_TRANSPORT_UNSUPPORTED` | The chosen coding agent cannot render the transport |
| `MCP_REQUIRED_ENV_MISSING` | At least one required environment variable is absent |
| `MCP_CONFIG_INVALID` | The stored canonical configuration fails validation |

For every warning:

- the run continues;
- the unresolved MCP is omitted from that node's materialized config;
- the launch API returns the warning;
- audit stores the warning;
- Run Console can display it after page reload.

Launch validation deliberately does not start a STDIO process or call a remote
endpoint. Connection, authentication, discovery, and availability failures can
only be observed by the coding-agent CLI during node execution. Rendered MCP
servers are non-required from the CLI's perspective so one unavailable server
does not fail agent startup solely because it is unavailable.

Failure to create, validate, or clean a runtime-owned configuration file is an
`AGENT_WORKSPACE_FAILED` node failure. This is different from an unresolved
reference warning because workspace isolation can no longer be guaranteed.

## REST API and UI

Add administrator endpoints and a `Global Settings -> MCP Servers` section for
listing, creating, editing, enabling/disabling, and deleting global records.

### Flow Editor

Add `MCP refs` to the selected AI-node panel. It is a multi-value tag selector
with global names as suggestions. Temporarily unknown refs remain visible and
are never silently deleted by parsing or editing.

### Launch and Run Console

The run-launch response adds a `warnings` array without changing success status.
The launch UI displays a non-blocking warning summary. Run Console reads the
same structured warning data from the run/audit APIs and groups it by AI node.

## Security and Observability

- Store only configuration templates and environment-variable names.
- Never persist expanded environment values in settings, run snapshots, audit,
  logs, or API responses.
- Redact configuration values from renderer errors; identify a failed field by
  name/path only.
- Do not include full config content in `agent_invocation_started` audit data.
- Log the canonical name and enabled/disabled status for troubleshooting.
- Restrict all MCP settings writes to administrators.
- Validate normalized names, URLs, transport-specific fields, argument types,
  placeholder syntax, and project-relative `cwd` paths at write time.
- Reject `cwd` traversal outside the project root.
- Treat STDIO commands as privileged configuration and expose their edit
  permission accordingly.

## Compatibility and Migration

- Existing Flow YAML without `mcp_refs` behaves as an empty list.
- Existing runs without `mcp_snapshot_json` behave as empty MCP configuration;
  runtime must not fall back to all global MCP settings.
- Existing runtime agent settings remain supported. MCP-specific keys are
  replaced by the node renderer so legacy MCP definitions in those templates
  cannot leak into an invocation.
- The current Qwen template contains example MCP servers. Migration removes
  those MCP keys from the default template; equivalent definitions can be
  created explicitly in global MCP settings if desired.
- The existing Codex `settings.json` behavior remains outside this feature;
  MCP support uses the native `.codex/config.toml` path.

## Testing Strategy

### Backend unit tests

- enabled global settings resolve;
- disabled global settings produce `MCP_REF_DISABLED`;
- deleting a referenced global setting produces `MCP_REF_NOT_FOUND`;
- duplicate node refs are de-duplicated deterministically;
- all five warning codes are produced with safe messages;
- launch warnings never block run creation;
- snapshot values remain unchanged after settings edits;
- existing runs without a snapshot resolve to an empty MCP set;
- authorization and optimistic locking for global CRUD;
- Flow parser, schema, validator, writer, package operations, and execution trace
  preserve `mcp_refs`.

### Renderer contract tests

- Claude JSON contains only selected servers and strict CLI flags.
- Qwen JSON contains only selected servers plus the exact allowlist.
- GigaCode JSON contains only selected servers plus the exact allowlist.
- Codex TOML contains only selected server tables and uses
  `--ignore-user-config`.
- Every renderer produces an explicit empty configuration.
- HTTP and STDIO canonical fields map correctly for every agent.
- Rendered outputs never contain expanded secrets.

### Integration tests

- A two-node Flow with disjoint `mcp_refs` never exposes node A's MCP server in
  node B's materialized configuration.
- An AI node with empty refs sees no user-configured MCP servers.
- A global settings edit changes only new runs.
- A missing environment variable produces a warning and omission, not a failed
  run.
- Quarantine and restore preserve repository-owned agent configuration after
  success and failure.

### Frontend tests

- Global MCP CRUD and administrator read-only behavior.
- AI-node tag selection and YAML round-trip.
- Unknown refs remain editable and visible.
- Launch and Run Console render structured warnings without treating the run as
  failed.

### Verification commands

- `cd backend && ./gradlew test`
- `cd frontend && npm run build`
- Run focused frontend tests for Settings, Flow Editor, Run
  Launch, and Run Console.

## Documentation Sources for Agent Behavior

- Claude Code MCP configuration and project/user scopes:
  <https://code.claude.com/docs/en/mcp>
- Qwen Code MCP scopes, `mcpServers`, and allow/deny behavior:
  <https://qwenlm.github.io/qwen-code-docs/en/users/features/mcp/>
- Codex MCP and project `.codex/config.toml` behavior:
  <https://learn.chatgpt.com/docs/extend/mcp>

GigaCode is treated as Qwen-compatible because that is the current runtime
contract in this repository. Its dedicated renderer and contract tests are the
boundary for deployment-specific differences.

## Acceptance Criteria

- Administrators can manage global MCP settings.
- Every AI node can persist `mcp_refs` through UI, API, and YAML round trips.
- Run launch records non-blocking warnings for every unresolved ref.
- A run uses a secret-free immutable snapshot of its resolved MCP definitions.
- Each agent receives only the current node's resolved MCP servers.
- A node with empty refs receives no user-configured MCP servers.
- Claude, Qwen, GigaCode, and Codex renderer tests pass.
- No expanded secret is stored or logged.
- Existing Flows and legacy runs remain compatible and default to no MCP.
