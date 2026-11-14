---
key: overview
title: About
group: About
order: 0
status: active
last_updated: 2026-11-11
---

# HG SDLC - from a task to changes in your project

**HG SDLC (Human Guided SDLC)** is an orchestrator that organizes an AI agent's work on a task as a controlled process under human supervision. You describe the task and start a prepared scenario, and the agent works with project files using the available context. The system manages the sequence of steps and transitions between them: it runs the agent, commands, and checks, requests the necessary information from a person, and pauses the process at points where a decision or approval of the result is required.

Human Guided SDLC reflects how the platform works: a person does not have to manually oversee every step but retains control wherever requirements need clarification, a decision needs to be made, or a result needs review. The selected scenario and the run’s approval mode determine which stages a task goes through, which checks run, and where human involvement is needed.

## What HG SDLC is for

Working on a task requires more than passing it to an agent: context must be retained between stages, necessary checks performed, and participant decisions recorded. Without a connected workflow, a person has to manually collect the results of the previous step and pass them to the agent again at the next stage.

HG SDLC lets you capture this way of working in a reusable scenario. For example, you can prepare a workflow for fixing bugs, adding tests, updating documentation, reviewing code, or developing new functionality.

In the scenario, the team defines which actions the agent performs, which commands and automated checks run, where human participation is required, and where the task should return if the result needs rework.

For each run, HG SDLC records execution history: completed steps, attempts, created artifacts, and human decisions. This makes it possible to understand what has been done, which step the task is at, why the workflow stopped, and what prompted rework.

## Who HG SDLC helps and how

- **People requesting work:** describe the expected result, start a scenario, and participate at designated decision points. For example, a product owner can use a prepared product scenario without delving into the workflow's technical configuration.
- **Developers:** delegate some coding work to an agent, inspect changes and check results, then accept the result or return it for rework with specific feedback. If a problem is easier to solve manually, temporarily take control through Human Takeover, make changes, and return the task to the controlled workflow.
- **People configuring the team's workflows:** create and version scenarios, configure agent instructions, connect skills and subagents, and add automated checks and approval points. Reusable scenarios and components can be stored in the catalog and synchronized with a Git repository.

The actions available in the interface depend on your [role and project access](roles.md). Different team members can configure workflows and carry out day-to-day task work.

HG SDLC does not replace a well-defined task, context, or checks, and does not itself make the AI agent stronger. Its purpose is to connect stages of work into a controlled process, retain its state and history, and show people where their decisions or intervention are needed.

## How a task moves through the platform

1. **Describe the task.** Choose a project and scenario, and describe what needs to change.
2. **Start the workflow.** This workflow is called a **Flow**: predefined steps for agent work, checks, and human participation. A specific execution of a Flow is called a **Run**. It has its own parameters, status, and history.
3. **Follow progress.** The platform prepares a **Workspace**, a working copy of files for that run, and gives the agent the task and project settings. The agent performs its steps, while commands included in the Flow check the result. The run view shows the current step, logs, changes, and generated documents or other files, called **artifacts**.
4. **Respond when your input is needed.** A point for requesting information or approval is called a **Human Gate**. It lets you clarify requirements or review a prepared result. At an approval step, you accept the work or describe what needs changing. Manual editing depends on the Gate's state and your permissions.
5. **Check the outcome.** After the workflow completes successfully, the platform sends changes to Git. The publication method is selected when starting the run.

Flows have versions: your team can change a workflow for future tasks, while each Run retains information about the components and parameters it used. This history helps explain execution, although identical settings do not guarantee identical AI responses on a repeat run.

## Example: add a guide to a project

A small task with a clear result is a useful first exercise. In the [tutorial](journeys/first-project.md), the agent is asked to create a file named `hello-hgsdlc.md` describing the project and check that the file exists.

This example uses a mode that requires a human response at every Gate. The agent creates the file, a configured command checks its presence, and you read the text at the approval step. Checking that a file exists confirms only its presence; you assess its contents.

If the text is incomplete, your feedback could be: “Add who this project is for and explain the user's first step.” Review the new version after rework. After the workflow completes successfully, the changes are pushed to a working branch in Git.

## Where you control the result

The **Run Console** shows which step is executing, what the agent or validation command reported, and which files changed. If the workflow is waiting for a person, open the current Gate and respond. If a step failed, inspect its message; available recovery actions depend on the error, the run state, and your role.

A Human Gate requires a response only when the selected [approval mode](capabilities/human-gates/gate-processing.md#gate-modes) requires one. Some modes skip selected Gates or all Gates. To review every Gate, choose `Require all gates`; the Flow must also contain the approval points you need.

Decide whether to remove control points after validating the workflow on real tasks and assessing its benefits and potential risks. The assessment may show that those controls need to remain. Define who makes each decision, the criteria, which action waits for approval, and where to escalate a disagreement.

Accepting a step's result does not grant prior permission for every agent command. Validation commands detect the problems they are designed to check, while team members assess the result and the quality of the changes. [Manual editing](capabilities/human-gates/human-takeover.md) lets you change files at a Gate that supports it; those changes also need checking.

## What you get at the end

- **Project changes:** code, documentation, or other files for the task. Review the complete diff before acceptance: the expected changes declared in a Flow do not restrict which files the agent can modify.
- **Execution records:** step states and attempts, logs, results of configured checks, and approval decisions.
- **A Git publication result:** a separate working branch, changes pushed to a selected branch, or a **Pull Request**. The outcome depends on the publication mode, connection permissions, and Git hosting support.

Sending changes to Git does not itself merge them into the main project version or deploy the application. Your team's rules govern those actions. If the work completed but the push failed, the publication status helps distinguish that situation from a workflow failure; see [publishing results](journeys/publish-result.md).

## What needs to be ready before you start

If your team already has HG SDLC, obtain its address, an account, and project access from your administrator. Ask which scenario to use for your first task. You do not need to install a server yourself when your team has already prepared the environment.

To run AI tasks, the installation needs a connected agent with model access, a project repository, and a compatible workflow catalog. An administrator or another authorized team member prepares these settings.

## If you are installing HG SDLC yourself

The [project README](../../../README.md) describes the installation methods. Choose one with the person who will operate the platform:

- [Locally from source](../../user-guide/getting-started/local-installation.md) — backend and frontend run on your machine, with PostgreSQL in Docker. The main path for exploring and developing the platform.
- [Through the user CLI](../../user-guide/getting-started/cli-installation.md) — install a published JAR build without cloning the source repository.
- [Production Docker Compose](../../user-guide/getting-started/docker-installation.md) — deploy PostgreSQL, backend, and frontend on a single Linux VM.

**The current backend Docker image installs only Qwen CLI.** The runtime supports Claude, GigaCode, Codex, and OpenCode when their CLI or ACP adapter is installed locally. The repository does not provide ready-made container images for those agents.

After installation and startup:

1. [Connect a coding agent](../../user-guide/getting-started/coding-agents.md).
2. [Add an SCM provider and a test repository](../../user-guide/team-setup/scm-providers.md).
3. [Connect the test catalog branch for your chosen agent](../../user-guide/tutorials/test-catalog.md).
4. [Run your first Flow](../../user-guide/tutorials/run-sample-flow.md).

For a short walkthrough within this handbook, see [your first project and Flow](journeys/first-project.md).

## Supported coding agents

| Agent | Runtime ID | Local ACP runtime | Current Docker image |
| --- | --- | --- | --- |
| Qwen | `qwen` | Yes | Yes |
| Claude | `claude` | Yes | No |
| GigaCode | `gigacode` | Yes | No |
| Codex | `codex` | Yes | No |
| OpenCode | `opencode` | Yes | No |

Flows, Skills, Subagents, and the test catalog branch must match the selected **Runtime ID**. Install and authenticate the CLI or ACP adapter on the machine running the backend; see the [connection instructions](../../user-guide/getting-started/coding-agents.md).

## Access after installation

- Local profile `local`: development account **`admin / admin`**.
- Production: the first `ADMIN` is created once through the [bootstrap procedure](../../user-guide/getting-started/docker-installation.md#первый-запуск).

`admin / admin` is intended only for local development and is not created in production. For an existing team installation, obtain the address and an account from your administrator.

## Documentation

- Within this handbook: [capability map](capability-map.md), [roles and permissions](roles.md), and [limitations and data](limitations.md).
- [Complete user guide](../../user-guide/README.md).
- [Installation and first startup](../../user-guide/getting-started/README.md).
- [Tutorials](../../user-guide/tutorials/README.md).
- [Creating Flows, Skills, and Subagents](../../user-guide/flow-authoring/README.md).
- [Users, teams, and scopes](../../user-guide/team-setup/README.md).
- [System reference](../../user-guide/reference/README.md).
- [Operations](../../user-guide/operations/README.md).
- [Troubleshooting](../../user-guide/getting-started/troubleshooting.md).

## For developers

- [Developer onboarding](../../onboarding/developer-onboarding.md).
- [Technical specification index](../../spec/README.md).
- [Release notes 2.4.0](../../releases/release-notes-2.4.0.md) (Russian) — benchmarks, Flow groups, environment fields, and external gates.
- [Upgrade 2.3.2 → 2.4.0](../../releases/upgrade-2.3.2-to-2.4.0.md) (Russian).
- [Upgrade 2.3.1 → 2.4.0](../../releases/upgrade-2.3.1-to-2.4.0.md) (Russian).
- [Release notes 2.1](../../releases/release-notes-2.1.0.md) — release history.
- [Contributing](../../../CONTRIBUTING.md).
- [Building the handbook and publishing to GitVerse Pages](publishing.md).

Build and test commands are listed in the [project README](../../../README.md#разработчикам).

## Capabilities and boundaries

In AI‑Disrupt PDLC terms, the platform primarily helps configure intent and implementation loops through a Flow. The validation spine and governance mesh are partially implemented; checking business outcomes after deployment (outcome check) remains a development direction. See [implementation boundaries and plans](limitations.md#relationship-to-ai-disrupt-pdlc).

AI can make mistakes, and a successful command confirms only what that command checked. Before accepting a result, verify that it meets the task requirements; use your team’s tests and code review practices for code changes.

A Run’s working copy is separate from other runs, but it does not by itself restrict the agent process’s operating system permissions. An administrator remains responsible for the execution environment. Code and task text may be sent to the selected agent and model provider, so consider this when choosing the data you work with. See [limitations and data handling](limitations.md) for details.

## Lessons from practice and knowledge to retain

The first months of use, described in the August 25, 2026 article “Practical implementation of AI‑Disrupt PDLC concepts,” showed the value of a unified history: scenario versions, results, reasons for rework, and human decisions remain visible. At that stage there was insufficient comparable data to assess speed or quality improvements; no specific percentage gain is attributed to the platform.

Compare tasks performed in HG SDLC with your usual approach using the whole team's time, result quality, and the cost of mistakes. An orchestrator does not itself make the agent stronger or replace a good specification, context, and checks.

The team's lasting asset is knowledge of the product and system, constraints, architectural decisions, and actual results. Instructions, skills, and the division of work into steps will change as models evolve. Recorded knowledge should accumulate independently of the chosen tool; validated scenarios help apply it, and execution history helps refine it.

## Documentation version

- Handbook revision date: **November 14, 2026**.
- Original handbook baseline: **2.2.0**; capability pages are updated for **2.3.2** and **2.4.0**. See [release notes 2.4.0](../../releases/release-notes-2.4.0.md) (Russian) for the new release.
- Baseline for capability descriptions: tag **`v2.2.0`**, commit **`ee2b155d`**.
- Release branch: **`release/2.2.0`**.

Feature availability depends on your role, settings, and installed agents. For a build with changes after the release, also check its tag or commit. Check the contents of published releases on [GitVerse releases](https://gitverse.ru/kakvsbere/hgsdlc/releases).

## Project and feedback

- The workflow concept, boundaries, and development directions follow the August 25, 2026 article “Practical implementation of AI‑Disrupt PDLC concepts.”
- [Project README](../../../README.md) — installation methods and the supported agent table.
- [Source code on GitVerse](https://gitverse.ru/kakvsbere/hgsdlc).
- [Project issues](https://gitverse.ru/kakvsbere/hgsdlc/tasktracker) — include the version, reproduction steps, and a log with secrets removed.
- [Apache 2.0 license](../../../LICENSE).
