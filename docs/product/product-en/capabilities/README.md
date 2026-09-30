---
key: capabilities
title: Feature documentation guidelines
group: For developers
order: 99
status: active
last_updated: 2026-09-28
---

# Feature documentation guidelines

Describe one task the reader can solve with HG SDLC. Start with its benefit and an example, then explain the steps and limitations.

## Domains

| Domain | Contents |
| --- | --- |
| [`access`](access/authentication.md) | Sign-in, users, teams, and roles. |
| [`projects`](projects/project-configuration.md) | Projects, repositories, and project settings. |
| [`catalog`](catalog/catalog-items.md) | Flows, Skills, Subagents, versions, and lifecycle. |
| [`flow-design`](flow-design/flow-authoring.md) | Creating, validating, and debugging Flows. |
| [`execution`](execution/run-launch.md) | Launch, execution, recovery, and schedules. |
| [`human-gates`](human-gates/gate-processing.md) | Human decisions, rework, and Human Takeover. |
| [`artifacts`](artifacts/workspace-code-artifacts.md) | Workspace, code, changes, and artifacts. |
| [`publication`](publication/catalog-publication.md) | Publishing the catalog and Run results. |
| [`integrations`](integrations/platform-connections.md) | External API, webhooks, SCM, MCP, and AI agents. |
| [`observability`](observability/overview-dashboard.md) | Run Console, audit, runtime status, team and autonomy analytics. |
| [`benchmarks`](benchmarks/benchmarking.md) | Experimental comparison of variants on task sets, judges, and export. |
| [`assistant`](assistant/contextual-assistant.md) | Contextual AI assistant. |
| [`operations`](operations/cli.md) | Installing, running, and updating the application through the CLI. |

## Required YAML frontmatter

```yaml
---
key: capabilities/execution/run-launch
id: RUN-001
title: Launching a Flow
group: Execution
order: 17
domain: execution
status: implemented
last_updated: 2026-09-28
---
```

## Writing guidelines

- Address the reader directly: “select a project,” “check the log.” When the system performs an action, name it explicitly.
- Start with the purpose of the section. Do not repeat headings such as “Value,” “Actors,” and “Prerequisites and triggers” on every page.
- Use terms from the [glossary](../glossary.md). Write “step,” “working directory,” and “rework” unless an exact UI name is needed.
- Keep command names, fields, and statuses unchanged. You can place the English button label alongside an explanation of the action.
- In “Who can use it,” specify roles and access scope. Describe system actions in “What the platform does” and user actions in “How to use it.” State the observable result and the conditions required to obtain it. Do not add a section unless it helps the reader.
- Distinguish human actions from automatic platform actions. Do not turn an aspiration from a specification into a promise of an existing feature.
- For an error, provide the next step: where to view it, what to check, and when a retry is possible.
- Check the description against [roles](../roles.md), [limitations](../limitations.md), and the related user journey.
- Do not promise identical model responses, full isolation, or automatic recovery without confirmation in the code.

## Example structure

```markdown
# Capability name

Briefly explain the task the reader will be able to solve. If useful,
provide a concrete example.

## Who can use it

Specify roles and team scope. Do not hide exceptions.

## Before you begin

What to prepare — only if it is not obvious from the steps.

## How to use it

User actions in execution order. For each, specify the location
in the UI and the observable result if needed for the next step.

## What the platform does

Automatic behavior and the conditions that trigger it — if these need
an explanation separate from user actions.

## Things to consider

Limitations and actions to take when errors occur.

## Where to find it

The application section name. UI paths refer to the installed
HG SDLC application, not the documentation website.

## Further reading

Links to the next step, related capabilities, and technical materials.
```

Only add sections that are useful for the particular capability. A parameter table is useful if it helps the reader prepare a Run; it does not need to duplicate steps already described.

## Numbering

An identifier is stable and is not reused after a feature is removed. Its prefix corresponds to the domain: `ACC`, `PRJ`, `CAT`, `FLW`, `RUN`, `HITL`, `ART`, `PUB`, `INT`, `OBS`, `BEN`, `AST`, `OPS`.
