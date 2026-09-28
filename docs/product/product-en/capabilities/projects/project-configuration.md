---
key: capabilities/projects/project-configuration
title: Project rules and publication templates
group: Projects
order: 12
status: implemented
last_updated: 2026-09-25
id: PRJ-002
domain: projects
---

# Project rules and publication templates

Write down the rules your agent needs to know about the project: how to build the code, which checks to run, and which style to follow. Commit message and Pull Request templates are also configured here.

The agent receives the rules as instructions. If a condition must be checked, add the corresponding command or contract to the Flow.

## Who can use it

- Platform operators configure all parameters.
- `TEAM_MEMBER` can edit rules for their team's projects.
- `PRODUCT_OWNER` can view the project but cannot edit rules or publication templates.

## Before you begin

- The project exists and is accessible to the user.
- The user opens the project settings.

## How it works

1. Open the project settings and select a rules template for your agent, or write the rules yourself.
2. Specify build and check commands, details of the project structure, and requirements for changes.
3. Save the rules and configure commit and Pull Request templates.
4. Create a new Run to check the settings. It receives a snapshot of them; runs that already exist retain their previous values.

## Things to consider

- An unsupported agent type for a rules template is rejected.
- Empty rules are allowed if the Flow and project policy do not require them.
- Settings are captured when a Run is created. After changing the rules, check them in a new run.

## Parameters and result

- Parameters: rules text and agent type, publication templates.
- Result: saved project context for new Runs.

## Permissions

`PRODUCT_OWNER` cannot edit rules. Publication templates can be edited by platform operators and authorized team members, except `PRODUCT_OWNER`.

## Where to find it

- In the application: `/projects/{projectId}/settings`.

Autonomy is assessed separately in [Analytics](../observability/analytics.md). These are metrics of human participation and Flow execution; this page has no setting for an allowed level of autonomy.

## Further reading

- [Workspace, code, and artifacts](../artifacts/workspace-code-artifacts.md)
- [Publishing results](../publication/run-result-publication.md)
- [Workspace Initialization](../../../../spec/execution/workspace_initialization/spec.md)
- [Workspace Initialization technical design](../../../../spec/execution/workspace_initialization/design.md)
