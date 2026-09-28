---
key: capabilities/integrations/platform-connections
title: SCM, MCP, and AI agent connections
group: Integrations
order: 26
status: implemented
last_updated: 2026-09-28
id: INT-002
domain: integrations
---

# SCM, MCP, and AI agent connections

Configure Git access and the agent's runtime environment so it can work with your code. Connect MCP servers if the process needs additional tools. The sections below explain what each connection is responsible for.

## Git hosting connections

An operator registers a connection with a type, base API URL, and credentials. The project references the connection, and the system checks that its host matches the project's repositories. The connection is used for Git access, pushing changes, and creating Pull Requests.

## MCP servers

`ADMIN` creates a server configuration, selects the transport, specifies environment variables, headers, a command, and secrets, checks the preview for the selected agent, and enables the server. An AI node references it through `mcp_refs`. The configuration is captured for the Run; secrets are masked in public views. The agent may need real credentials to operate.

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
- Only `ADMIN` edits MCP settings containing secrets.

## Where to find it

- In the application: `/settings`.

## Further reading

- [Project management](../projects/project-management.md)
- [Launching a Flow](../execution/run-launch.md)
- [Publishing results](../publication/run-result-publication.md)
- MCP and SCM capabilities are described in the [2.0 release notes](../../../../releases/release-notes-2.0.0.md).
- Model selection is described in the [2.1 release notes](../../../../releases/release-notes-2.1.0.md).
