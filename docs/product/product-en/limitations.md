---
key: limitations
title: Limitations and data
group: About
order: 3.1
status: active
last_updated: 2026-10-30
---

# Limitations and handling data

Before working on a shared server, check who can see the data and what information the agent receives. This section helps you choose suitable settings and understand the boundaries of the current implementation.

## Relationship to AI-Disrupt PDLC

HG SDLC lets a team configure intent and implementation loops through a Flow. The validation spine and governance mesh are partially implemented: validation steps, roles, Gates, and decision history are available. A complete evidence bundle, risk-adaptive permissions, and control across the entire lifecycle require further work.

When preparing a scenario, connect intent and hypotheses to architectural decisions, specifications, implementation, and checks. A failed check should then identify the violated requirement and where to return the work. This is a requirement for process design; a Run log alone does not provide that traceability. OpenFastTrace is one possible tool for linking requirements and checks when using OpenSpec.

Run automated checks where a verifiable result appears. At each Human Gate, define the reviewer, decision criteria, blocked action, and escalation path for disagreements — a map of human participation in decision-making. Decisions need changes, artifacts, and check results; an agent's claim that the work is done is insufficient.

**Outcome check** remains a development direction. After deployment, return to the original hypothesis, configure and measure business metrics, and feed the results into the next change cycle. A technically accepted change and a successful Run do not yet prove that the business goal was achieved. [Run analytics](capabilities/observability/analytics.md) helps investigate workflow execution but does not replace that cycle.

## Versions and repeatability

A Run saves launch parameters and component versions. Repeating execution helps reproduce the conditions, but model responses and external service state may change. This handbook targets release 2.2.0 with tag `v2.2.0`; the revision date is listed [on the home page](README.md#documentation-version). For a build with changes after the release, also check the tag or commit, and check feature availability against its role, configuration, and agent requirements.

## Access to team data

Projects, Runs, and Gates are restricted to the user's team, except for global operators. **Analytics has an exception:** in the current code, its API is available to the four main roles and filters data by request parameters without restricting it by team membership. Selecting your own team by default in the UI does not isolate analytics data. Consider this when choosing who can access a shared installation; see [permissions](roles.md).

The catalog is also available to authenticated users: `team` scope determines ownership and publication, not the confidentiality of an item's details.

## Agents and external services

The agent runs with the permissions of the configured process. Separate Run working directories do not replace OS or container isolation. Project rules are instructions to the agent; change validation is defined separately through Flow contracts and commands.

Task context, source code, and screen contents may be sent to the configured agent and model provider. Masking known secret fields in the UI and assistant context does not guarantee removal of arbitrary secrets from task text, files, and logs. Configure connections and the data you send according to your team's requirements.

## History and file retention

History includes Run states, node attempts, and Gate decisions. The audit trail does not record every user or agent action. Full automatic or manual purge removes both Run history and local files. For historical Runs marked as partially cleaned, database history remains available until full purge.

Publication and failure snapshots across multiple repositories can partially succeed. Check the result for each repository separately. A snapshot of a `FAILED` Run is saved on the remote `failure/<runId>` branch without changing regular publication. An unresolved local snapshot protects the Run from purge. A branch already pushed remains in Git after the Run is deleted. See [details](capabilities/publication/run-result-publication.md).

## Experimental features

[Benchmark](capabilities/benchmarks/benchmarking.md) is available to platform operators at `/benchmark` inside the installed application and is hidden from the main menu. Its results depend on the selected tasks, models, and evaluation method.

**The product owner interface is experimental.** It focuses on the task, progress, results, and human decisions and is an initial step from SDLC toward PDLC. Its launch form is available at `/product-pipeline`; the documented [roles and launch conditions](capabilities/execution/run-launch.md) still apply.

## Development directions

The following directions are described in the August 25, 2026 article. They outline further work and do not mean that the listed capabilities are already available as complete features.

- **Digital employees.** Combine several AI scenarios into a working role with a single entry point that selects a suitable scenario for the task. Early experiments use existing schedules and MCP for one or two scenarios, such as reviews or bug fixes. One example reads assigned Jira tasks, performs the work, creates a PR, and moves the task to a state awaiting human review. A convenient, integrated role remains a development goal.
- **Context management.** Prepare the knowledge each stage needs about products, systems, repositories, contracts, and owners. A knowledge graph or another structured model should account for freshness, provenance, applicability, and access rights (Context Supply Chain). Connecting a source through MCP alone does not solve this problem; putting more documents into context can hinder the work.
- **Improving workflows from execution history.** Analyze recurring causes of Rework and Human Takeover and propose changes to instructions, skills, and the sequence of steps. A person accepts or rejects each proposal. Human feedback is a signal to validate: requirements may have changed, or a correction may reflect a personal preference. Fewer returns caused by weaker checks are not an improvement; quality criteria and risk boundaries must remain intact.
- **Approval by several people.** Add Human Gates that require approval from multiple participants.

Accumulated product and system knowledge should survive changes of models and tools. Eventually, business hypothesis outcomes can complement execution history and inform the next intent cycle; a person remains responsible for deciding which goal to pursue.

## How to read addresses in this handbook

UI paths such as `/settings` and `/run-console` refer to your HG SDLC installation, not the documentation website. Technical guides and source files open in the GitVerse repository and require network access. Feature descriptions within the handbook are available through its menu and search.
