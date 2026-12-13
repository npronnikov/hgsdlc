---
key: capability-map
title: HG SDLC capability map
group: About
order: 1
status: active
last_updated: 2026-09-29
---

# HG SDLC capability map

Find your task in the list and open its description. Each section explains who can use the capability, how to use it, and what to check if an error occurs.

## Statuses

| Status | Meaning |
| --- | --- |
| Implemented (`implemented`) | The feature is implemented in the target release 2.2.0 (`v2.2.0`); availability depends on your role, settings, and installed agents. |
| Experimental (`experimental`) | The feature is implemented but has experimental status and availability restrictions. |
| Partial (`partial`) | A useful scenario is available, but the description explicitly records its limitations. |
| Planned (`planned`) | The feature is described as a future direction but is not yet available to users. |
| Deprecated (`deprecated`) | The feature is being retired and should not be used in new scenarios. |

## High-level map

```text
HG SDLC
├── Access and work organization
├── Projects and repositories
├── Flow / Skill / Subagent catalog
├── Flow design and debugging
├── Runs and schedules
├── Human-in-the-loop
├── Code, workspace, and artifacts
├── Result publication
├── Integrations and platform connections
├── Observability and analytics
├── Application installation and management
├── Quality evaluation
└── AI assistant
```

## Feature registry

### 1. Access and work organization

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| ACC-001 | Authentication and sessions | Implemented | [Description](capabilities/access/authentication.md) |
| ACC-002 | User and team management | Implemented | [Description](capabilities/access/user-team-management.md) |

### 2. Projects and repositories

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| PRJ-001 | Project and repository management | Implemented | [Description](capabilities/projects/project-management.md) |
| PRJ-002 | Project rules and publication templates | Implemented | [Description](capabilities/projects/project-configuration.md) |

### 3. Reusable component catalog

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| CAT-001 | Flow, Skill, and Subagent catalog | Implemented | [Description](capabilities/catalog/catalog-items.md) |
| CAT-002 | Catalog versioning and lifecycle | Implemented | [Description](capabilities/catalog/catalog-versioning.md) |

Development rules are not a separate entity in the global catalog: in the current version, they are configured at the project level.

### 4. Workflow design

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| FLW-001 | Visual and YAML Flow editing | Implemented | [Description](capabilities/flow-design/flow-authoring.md) |
| FLW-002 | Flow validation and debug runs | Implemented | [Description](capabilities/flow-design/flow-validation-debug.md) |

### 5. Workflow execution

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| RUN-001 | Launching a Flow | Implemented | [Description](capabilities/execution/run-launch.md) |
| RUN-002 | Managing the Run lifecycle | Implemented | [Description](capabilities/execution/run-lifecycle.md) |
| RUN-003 | Scheduled runs | Implemented | [Description](capabilities/execution/run-schedule.md) |

Flow execution is implemented; the simplified **product owner interface has experimental status**. See [launch options](capabilities/execution/run-launch.md).

### 6. Human-in-the-loop

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| HITL-001 | Processing Human Gates | Implemented | [Description](capabilities/human-gates/gate-processing.md) |
| HITL-002 | Human takeover | Implemented | [Description](capabilities/human-gates/human-takeover.md) |

### 7. Code and artifacts

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| ART-001 | Run working files, changes, and artifacts | Implemented | [Description](capabilities/artifacts/workspace-code-artifacts.md) |

### 8. Publication

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| PUB-001 | Catalog approval and publication | Implemented | [Description](capabilities/publication/catalog-publication.md) |
| PUB-002 | Publishing Run results | Implemented | [Description](capabilities/publication/run-result-publication.md) |

### 9. Integrations

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| INT-001 | External API and webhooks | Implemented | [Description](capabilities/integrations/webhooks-external-api.md) |
| INT-002 | SCM, MCP, and coding agent connections | Implemented | [Description](capabilities/integrations/platform-connections.md) |

### 10. Observability

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| OBS-001 | Run Console, audit, and diagnostics | Implemented | [Description](capabilities/observability/run-observability.md) |
| OBS-002 | Server status and working file cleanup | Implemented | [Description](capabilities/observability/platform-state.md) |
| OBS-003 | Development status overview | Implemented | [Description](capabilities/observability/overview-dashboard.md) |
| OBS-004 | Team and project autonomy analytics | Implemented | [Description](capabilities/observability/analytics.md) |

### 11. Quality evaluation

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| BEN-001 | Benchmarking | Experimental | [Description](capabilities/benchmarks/benchmarking.md) |

### 12. AI assistant

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| AST-001 | Contextual chat and change proposals | Implemented | [Description](capabilities/assistant/contextual-assistant.md) |

### 13. Application installation and management

| ID | Capability | Status | Details |
| --- | --- | --- | --- |
| OPS-002 | Initial setup | Implemented | [Description](capabilities/operations/first-run-setup.md) |

## How the capabilities connect

1. An administrator connects SCM, a coding agent, and MCP servers if needed.
2. A user creates a project and links it to one or more repositories.
3. A configurator creates or selects a Flow, Skills, and Subagents.
4. An operator launches the Flow manually, on a schedule, or through an integration.
5. The runtime executes the steps, records changes, and pauses at Gates that require a response according to the approval mode.
6. An authorized user accepts the result, requests rework, or takes over the work.
7. The platform publishes branches or Pull Requests and saves the execution and decision history.
8. Results appear in analytics and are used by external systems through events and APIs; experimental Benchmark compares variants on sets of tasks.
