---
key: capabilities/projects/project-management
title: Project and repository management
group: Projects
order: 11
status: implemented
last_updated: 2026-09-25
id: PRJ-001
domain: projects
---

# Project and repository management

Start with a project: specify a team and connect the repositories the agent will work with. A single project can bring together several repositories, such as backend and frontend.

## Who can use it

- `ADMIN` and `FLOW_CONFIGURATOR` work with all projects.
- `PRODUCT_OWNER` and `TEAM_MEMBER` work with their team's projects.

## Before you begin

- The team that owns the project exists.
- A suitable SCM connection is configured for remote repositories.
- The user creates or opens a project.

## How it works

1. Enter the project name and the owning team.
2. Add one or more Git repositories.
3. Give each repository a short, unique name — an alias — and a default source branch.
4. Select an SCM connection to the same Git hosting service.
5. Save the project. When launching a Flow, you can select the repositories you need, map them to names in the Flow, and specify branches.

## Things to consider

- Duplicate aliases are rejected.
- The repository host must match the selected SCM connection.
- A project can be archived to exclude it from new workflows.
- Physical deletion is available only when current data constraints allow it.

## Parameters and result

- Parameters: name, team ID, repositories, SCM connection, and project description.
- Result: a project with a stable ID, access scope, and repository settings.

## Permissions

Team users can create projects only within their own team. Only `ADMIN` can change the team of an existing project.

## Where to find it

- In the application: `/projects`.

## Further reading

- [Project settings](project-configuration.md)
- [Launching a Flow](../execution/run-launch.md)
- [Platform connections](../integrations/platform-connections.md)
- The multi-repository model is described in the [2.0 release notes](../../../../releases/release-notes-2.0.0.md).
