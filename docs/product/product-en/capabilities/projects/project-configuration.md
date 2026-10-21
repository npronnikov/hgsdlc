---
key: capabilities/projects/project-configuration
title: Project rules and publication templates
group: Projects
order: 12
status: implemented
last_updated: 2026-10-21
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
4. Create a new Run to check the project rules. It receives a snapshot of those rules; existing Runs retain their previous rules. Publication templates are selected when publication is attempted.

## Publication templates

The application ships five default templates: publication commit message, approval commit message, takeover snapshot commit message, PR title, and PR body. Until a project saves its own set, all five packaged templates are used.

Saving replaces the complete set. The five values are stored as one project record in the shared database and do not depend on the workspace location. After confirmation, the “Restore all default templates” button removes all five project values, so the current packaged templates apply again. The interface warns that confirming a reset may discard unsaved editor changes.

Filesystem overrides from previous versions are neither imported nor used. The application does not modify or delete those legacy files. To restore their values, save a complete set again in project settings.

## Things to consider

- An unsupported agent type for a rules template is rejected.
- Empty rules are allowed if the Flow and project policy do not require them.
- Rules are captured when a Run is created. After changing them, check the rules in a new Run. All commits and PRs in one publication attempt use one template set; a new attempt reads the set again.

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
