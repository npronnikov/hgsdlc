---
key: roles
title: Roles and permissions
group: About
order: 2
status: active
last_updated: 2026-09-25
---

# Roles and permissions

If a button is missing or an action is unavailable, start by checking your role. HG SDLC has platform-wide roles and team roles. Access also depends on the project's team and the state of the Run or Gate.

## Global roles

### `ADMIN`

Platform administrator. Manages users and teams, settings, API keys, MCP/SCM connections, the catalog, runs, publications, and benchmarks.

### `FLOW_CONFIGURATOR`

Platform operator and configurator. Creates and publishes catalog items and manages runs, schedules, the runtime, and benchmarks. User management and certain sensitive operations, such as MCP secrets and API keys, remain restricted to `ADMIN`.

## Team roles

### `PRODUCT_OWNER`

Works with projects belonging to their team; analytics has the exception described below. Can create team projects, view the catalog, and launch the “idea → development” product workflow. Cannot edit the catalog, project rules, or publication templates, manage Runs through the technical console, or manage schedules.

### `TEAM_MEMBER`

Works with projects belonging to their team; analytics has the exception described below. Can view and modify accessible projects and work with Runs and Human Gates within their team. Cannot launch the product workflow and does not have platform operator permissions.

### `TECH_APPROVER`

Retained for compatibility. Choose current roles for new users; permission to respond to Gates depends on current rules and project access.

## Key capabilities matrix

| Capability | ADMIN | FLOW_CONFIGURATOR | PRODUCT_OWNER | TEAM_MEMBER |
| --- | --- | --- | --- | --- |
| View the global catalog | Yes | Yes | Yes | Yes¹ |
| Edit and publish the catalog | Yes | Yes | No | No |
| Create a project | Yes | Yes | Within their team | Within their team |
| View projects and Runs | All | All | Their team | Their team |
| Edit project rules | Yes | Yes | No | Within their team |
| Launch from Product Pipeline | Yes | Yes | Within their team | No |
| Launch and manage through Run Console | Yes | Yes | No | Within their team |
| Respond to Human Gates | Yes | Yes | Within their team | Within their team |
| Manage schedules | Yes | Yes | No | Within their team |
| Use experimental Benchmark via a direct link | Yes | Yes | No | No |
| View analytics for selected teams | Yes | Yes | Yes, without restriction to their team | Yes, without restriction to their team |
| Manage users and teams | Yes | No | No | No |
| Edit MCP and API keys | Yes | Limited² | No | No |

¹ The REST catalog is accessible to authenticated users; individual UI routes may provide a narrower view.

² `FLOW_CONFIGURATOR` can edit ordinary runtime, catalog, and SCM settings, but managing MCP configuration containing secrets and API keys requires `ADMIN`.

Analytics is available to all four listed roles. This is an exception to the usual team restriction for projects: the current analytics API filters data by request parameters without restricting it to the user's team. The UI merely selects the user's own team by default; see the [analytics description](capabilities/observability/analytics.md). Benchmark is available only to platform operators at `/benchmark` in the installed application and is absent from the main menu.

## Visibility rules

- Global operators can see projects, Runs, Gates, and schedules across all teams.
- A team user's access to projects, Runs, and Gates is limited to their own team. Analytics and the shared catalog have the separate rules described above.
- A request for an object outside the accessible team returns it as unavailable to avoid disclosing its existence.
- The server checks action permissions; hiding a button or UI route is an additional safeguard, not the source of truth.

## Checking permissions

If an expected action is unavailable, check your role, the project's team, and the object's state. When contacting your administrator, include the application version, section, and action.
