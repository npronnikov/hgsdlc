---
key: limitations
title: Limitations and data
group: About
order: 3.1
status: active
last_updated: 2026-09-28
---

# Limitations and handling data

Before working on a shared server, check who can see the data and what information the agent receives. This section helps you choose suitable settings and understand the boundaries of the current implementation.

## Versions and repeatability

A Run saves launch parameters and component versions. Repeating execution helps reproduce the conditions, but model responses and external service state may change. This handbook targets release 2.2.0 with tag `v2.2.0`; the revision date is listed [on the home page](README.md#documentation-version). For a build with changes after the release, also check the tag or commit, and check feature availability against its role, configuration, and agent requirements.

## Access to team data

Projects, Runs, and Gates are restricted to the user's team, except for global operators. **Analytics has an exception:** in the current code, its API is available to the four main roles and filters data by request parameters without restricting it by team membership. Selecting your own team by default in the UI does not isolate analytics data. Consider this when choosing who can access a shared installation; see [permissions](roles.md).

The catalog is also available to authenticated users: `team` scope determines ownership and publication, not the confidentiality of an item's details.

## Agents and external services

The agent runs with the permissions of the configured process. Separate Run working directories do not replace OS or container isolation. Project rules are instructions to the agent; change validation is defined separately through Flow contracts and commands.

Task context, source code, and screen contents may be sent to the configured agent and model provider. Masking known secret fields in the UI and assistant context does not guarantee removal of arbitrary secrets from task text, files, and logs. Configure connections and the data you send according to your team's requirements.

## History and file retention

History includes Run states, node attempts, and Gate decisions. The audit trail does not record every user or agent action. After workspace cleanup, history is retained, but files removed from that workspace can no longer be viewed or published.

Publication to multiple repositories can partially succeed. Check the result for each repository separately. Retrying publication and Force publish have different conditions; see [details](capabilities/publication/run-result-publication.md).

## Experimental features

[Benchmark](capabilities/benchmarks/benchmarking.md) is available to platform operators at `/benchmark` inside the installed application and is hidden from the main menu. Its results depend on the selected tasks, models, and evaluation method.

## How to read addresses in this handbook

UI paths such as `/settings` and `/run-console` refer to your HG SDLC installation, not the documentation website. Technical guides and source files open in the GitVerse repository and require network access. Feature descriptions within the handbook are available through its menu and search.
