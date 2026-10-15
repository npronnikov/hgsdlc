# Proposal

## Why

The agent catalog is YAML-driven, but skill metadata, MCP dispatch and paths, process environment, and parser selection still depend on agent names in Java. A new ACP agent must be connectable by adding one descriptor without editing production Java or TypeScript.

## What Changes

- Extend the existing descriptor with skill frontmatter, workspace paths, MCP format/path/arguments/merge sections, process environment and home/auth inheritance, and log/usage profiles.
- Select reusable implementations by format rather than agent identity. Preserve existing agents' behavior and persisted command overrides.
- Remove named provider constants and obsolete per-agent workspace strategies.
- Validate descriptors at startup and exercise a YAML-only agent through persistence, materialization, MCP, preview, parsing, and ACP fixture startup.

## Capabilities

### New Capabilities

- `coding-agent-catalog`: YAML is the authoritative configuration for ACP agent integrations and frontend metadata.

### Modified Capabilities

None.

## Impact

Backend settings, catalog, workspace, MCP, launcher, parsers, and their tests. Existing frontend catalog contracts remain compatible. No database migration or new dependency is required. Existing HTML work in the checkout is outside this implementation.
