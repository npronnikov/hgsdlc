---
key: capabilities/catalog/catalog-items
title: Flow, Skill, and Subagent catalog
group: Catalog
order: 13
status: implemented
last_updated: 2026-09-28
id: CAT-001
domain: catalog
---

# Flow, Skill, and Subagent catalog

The catalog stores Flow processes, Skill instructions, and descriptions of specialized Subagents. Prepare them once and reuse them across projects.

## Catalog contents

| Entity | Purpose |
| --- | --- |
| Flow | Defines the development process graph: steps, transitions, requests for input, approvals, and result requirements — required artifacts and permitted file changes (result contracts). |
| Skill | Contains instructions and supporting files for an agent. |
| Subagent | Describes a specialized helper agent for an AI node. |

Project rules are configured within the project and are not part of the global catalog.

## Catalog scopes

- `team` — the entity belongs to a team, requires a team code, and can be published directly by a platform operator.
- `organization` — the shared organization catalog; publication requires approval.

The catalog scope determines ownership and the publication channel. It does not hide the card from other teams: authenticated users can read the catalog, subject to UI restrictions. The `run`/`project` artifact scope serves a different purpose.

## Who can use it

- All signed-in users can retrieve the available catalog through the API.
- `ADMIN`, `FLOW_CONFIGURATOR`, and `PRODUCT_OWNER` can view catalog cards in the UI.
- `ADMIN` and `FLOW_CONFIGURATOR` can edit them.

## How it works

1. Find the Flow, Skill, or Subagent you need by name, tags, or status.
2. Open its card and select a version.
3. If you have editing permissions, create a draft of a new entity or version.
4. Add the content: a graph or YAML for a Flow, instructions and files for a Skill, or a role description for a Subagent.
5. Check the Flow's dependencies on Skills, Subagents, and MCP servers.
6. Publish the verified version to use it in production runs.

## Things to consider

- Validation rejects references to missing or unavailable versions.
- A draft cannot be used as a regular published dependency, except in the designated debug scenario.
- Deprecated versions remain in the history but are not recommended for new runs.

## Parameters and result

- Parameters: description, version, tags, content, and dependency references.
- Result: a catalog item version that a Flow or Run can reference.

## Where to find it

- In the application: `/flows`, `/skills`, `/subagents`, and their respective editor pages.

## Further reading

- [Catalog versioning](catalog-versioning.md)
- [Editing a Flow](../flow-design/flow-authoring.md)
- [Workspace Initialization](../../../../spec/execution/workspace_initialization/spec.md)
