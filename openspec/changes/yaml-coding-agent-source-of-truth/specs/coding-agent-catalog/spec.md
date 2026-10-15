# Spec Delta

## Purpose

Provide one authoritative YAML catalog for configuring coding agents across the UI, catalog, workspace, and ACP runtime.

## ADDED Requirements

### Requirement: YAML-only agent integration
The system SHALL accept an ACP agent declared only in YAML and use its descriptor for catalog metadata, skill validation, workspace paths, MCP rendering and preview, process environment, and parser selection. The implementation SHALL reuse supported format handlers independently of agent identity.

#### Scenario: Add an agent with existing formats
- **WHEN** an administrator adds a new descriptor with a new ID, supported profiles, custom paths and frontmatter
- **THEN** the agent appears in the API catalog, can be selected and persisted, and uses the configured paths, validation rules, MCP configuration and process environment without Java or TypeScript changes

### Requirement: Consistent configuration paths
The system SHALL use the same descriptor for MCP preview and runtime materialization. MCP embedded in agent settings SHALL follow the configured settings path unless an explicit MCP path is supplied and SHALL preserve unrelated settings when merge sections are configured.

#### Scenario: Relocate settings
- **WHEN** an agent's settings path changes and its MCP path is omitted
- **THEN** runtime settings and MCP are written to the new path and preview reports that path

### Requirement: Configuration validation
The system SHALL reject unknown formats, missing resources, malformed identifiers, invalid environment settings, and workspace paths escaping the workspace before serving requests. Exactly one descriptor SHALL be the default.

#### Scenario: Invalid descriptor
- **WHEN** a descriptor references an unsupported format or an escaping path
- **THEN** startup fails with an error identifying the configuration problem

### Requirement: Existing integration compatibility
The system SHALL preserve existing agent file formats, required skill fields, MCP arguments, process authorization inheritance, uppercase persisted provider values, and the precedence of saved launch commands over YAML defaults.

#### Scenario: Saved command override
- **WHEN** an agent has both a YAML launch command and a saved runtime launch command
- **THEN** the saved command is used and the YAML command remains available as the default

#### Scenario: Historical or unknown log source
- **WHEN** a run lacks an agent snapshot or references a removed descriptor
- **THEN** absent snapshots use the configured default and unknown raw log formats remain readable without assuming a named agent
