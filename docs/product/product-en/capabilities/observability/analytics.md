---
key: capabilities/observability/analytics
title: Team and project autonomy analytics
group: Observability
order: 29.5
status: implemented
last_updated: 2026-09-28
id: OBS-004
domain: observability
---

# Team and project autonomy analytics

See where the team spends time: on agent work, waiting for a response, or rework. Comparing periods helps identify processes that frequently need manual intervention.

## Who can use it

`ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER`, and `TEAM_MEMBER`. If the user belongs to a team, the interface selects it by default. The filters can be changed.

## How it works

1. Open Analytics and select a period: 7, 30, or 90 days.
2. Specify a team and project. If you belong to a team, it is selected by default, but you can change the filter.
3. On the teams tab, compare run results, durations, token usage where data is available, and human participation.
4. Open a member to view their runs. Automatic runs are counted separately.
5. On the autonomy tab, compare the project with the previous period: how much human participation is planned in the Flow, and how many approvals, waits, and rework cycles occurred in practice.

## Limitations

- Autonomy here refers to measured indicators, not a configurable permission for the agent to work without a human. Checkpoints are defined by the Flow and launch modes.
- Incomplete token and timing data is accompanied by coverage indicators; missing measurements do not mean zero costs.
- In the current implementation, analytics filtering is determined by the submitted parameters rather than the current user's team membership. The server admits the listed roles but does not limit the dataset to the user's own team. The initial UI filter does not provide data isolation.
- A nonexistent team or a project outside the selected team is rejected as an invalid request scope.

## Parameters and result

- Parameters: period, team and project filters; a member for drill-down details.
- Result: a summary, comparison with the previous period, Flow metrics, and a list of runs.

## Where to find it

- In the application: `/analytics`, teams and autonomy tabs.

## Further reading

- [Development status overview](overview-dashboard.md)
- [Run Console and audit](run-observability.md)
- [Project settings](../projects/project-configuration.md)
