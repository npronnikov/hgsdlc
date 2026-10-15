# Design

## Context

See proposal.md. The branch already binds `runtime.agent-descriptors`, exposes a frontend catalog and constructs shared ACP workspace strategies. Remaining behavior dispatch is agent-name-based. The user approved completing that design and requested implementation in the current branch.

## Goals / Non-Goals

**Goals:** YAML-only registration for agents using existing ACP and configuration formats, preserving current behavior and DB values.

**Non-Goals:** A programmable YAML language, arbitrary new protocol support without a handler, live CLI authorization setup, unrelated UI or existing HTML changes.

## Decisions

- Extend the existing descriptor, rather than maintaining a second integration registry keyed by agent name. Add `skills-path`, `subagents-path`, `skill-frontmatter`, `mcp`, `process`, `log-format`, and `usage-format`.
- Keep generic defaults for the conventional hidden workspace layout and neutral parser behavior. Explicit YAML entries preserve all built-in integration choices. Format enums represent executable capabilities, not an agent list; binding rejects unknown formats.
- MCP handlers receive the configured path and arguments through their render request. `mcp.path` falls back to `settings-path`. `merge-sections` identifies top-level JSON sections replaced while retaining existing settings. Both preview and runtime resolve from the same descriptor.
- Process settings contain environment values and optional workspace-local home isolation (`home-env`, `home-path`, `inherited-home`, `inherit-files`). Existing credentials are copied only if the destination is absent. Source home uses the named environment variable, then a user-home-relative directory.
- Log and usage handlers retain existing algorithms and are selected by descriptor format. ACP-normalized events retain precedence. Unknown historical agents use plain logs and unknown usage rather than an implicit named-agent parser.
- Provider value records only validate syntax and normalize persisted values. Application services own supported-agent validation. Remove obsolete workspace strategies and helper mappings rather than maintaining fallback copies.
- Derive private runtime paths from the descriptor (with optional `private-paths` overrides) for git excludes, review filtering, code-tree visibility and benchmark diffs. Custom workspace layouts and isolated auth homes must not become repository changes simply because their names differ from the original hidden directory.
- Paths are canonicalized before use. Private paths are workspace-relative and translated to a repository scope only when inside that repository. Descriptor-derived top-level components and rules files are reserved aliases; project writes, selection of persisted repositories, and bootstrap of persisted runs revalidate them before agent code can clear skills directories.

## Risks / Trade-offs

- Configuration can select only implemented formats; new formats require a handler, which is intentional.
- Path or format changes can break CLI discovery; preserve existing descriptor values and test a custom layout.
- Saved DB commands override YAML; document this and retain existing tests.
- Environment/auth inheritance must preserve existing target files and stay inside the workspace; test both properties.

## Migration Plan

Deploy configuration and code together. No schema change is required. Existing agent IDs keep their uppercase database representation. Rollback restores both code and descriptors. Keep the user's existing HTML edits untouched.
