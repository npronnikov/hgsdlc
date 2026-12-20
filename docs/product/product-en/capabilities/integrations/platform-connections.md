---
key: capabilities/integrations/platform-connections
title: SCM, MCP, and AI agent connections
group: Integrations
order: 26
status: implemented
last_updated: 2026-12-20
id: INT-002
domain: integrations
---

# SCM, MCP, and AI agent connections

Configure Git access and the agent's runtime environment so it can work with your code. Connect MCP servers if the process needs additional tools. The sections below explain what each connection is responsible for.

## Git hosting connections

An operator registers a connection with a type, base API URL, and credentials. The project references the connection, and the system checks that its host matches the project's repositories. The connection is used for Git access, pushing changes, and creating Pull Requests.

## MCP servers

`ADMIN` manages global MCP servers; users allowed to edit project settings manage that project's servers. A project server overrides a global server with the same name, even when disabled. AI nodes reference servers through `mcp_refs`. After a project and Flow are selected, the launch form checks the refs early and shows unavailable node → server mappings; launch stays blocked until the check succeeds. The configuration is captured for the Run, and secrets are masked in public views.

SCM and MCP use the shared encrypted integration secret store. When an MCP secret is rotated, existing runs retain their version until the server is deleted. Upgrade to the shared secret store requires re-entering credentials previously stored in plaintext columns.

## Agent runtime environment

Qwen, Claude, GigaCode, Codex, and OpenCode are supported. The selected agent's CLI/ACP adapter must be installed and authenticated separately. The application itself can start without GigaCode; the agent is required for AI workflows that use it.

A platform operator configures the agent launch command, ACP process limits, timeouts, and the default model. At launch, the system retrieves the model catalog, runs preflight checks, and records both the requested model and the model actually selected.

## How it works

1. Create a connection and check its parameters.
2. Save secrets in the settings intended for them.
3. Specify the connection in a project or Flow.
4. Create a test Run. At startup, the platform checks connection availability and saves a configuration snapshot.
5. If an error occurs, open the launch, step, or publication diagnostics to identify the connection that needs fixing.

## Things to consider

- If an MCP server is disabled, check references to it in the Flow and the connection state before launch.
- The preview masks known secret fields and shows required parameters that have not been filled in.
- A model that disappears after startup is not silently replaced during an AI node.
- An incorrect SCM host or invalid credentials block the corresponding operation.

## Permissions

- Authenticated users can view general settings within the interface available to them.
- `ADMIN` and `FLOW_CONFIGURATOR` edit runtime, catalog, and SCM settings.
- Only `ADMIN` edits global MCP settings; project settings editors other than `PRODUCT_OWNER` edit project MCP settings.

## Where to find it

- In the application: `/settings` for global servers and Project Settings for project servers.

## Further reading

- [Changes in 2.3.2](../../../../releases/release-notes-2.3.2.md) (Russian)
- [Project management](../projects/project-management.md)
- [Launching a Flow](../execution/run-launch.md)
- [Publishing results](../publication/run-result-publication.md)
- MCP and SCM capabilities are described in the [2.0 release notes](../../../../releases/release-notes-2.0.0.md).
- Model selection is described in the [2.1 release notes](../../../../releases/release-notes-2.1.0.md).
