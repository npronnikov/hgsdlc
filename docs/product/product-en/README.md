---
key: overview
title: About
group: About
order: 0
status: active
last_updated: 2026-09-28
---

# HG SDLC — from a task to changes in your project

**Human Guided SDLC (HG SDLC)** helps teams carry out development tasks with AI coding agents. You describe the task and start a prepared workflow. The agent works with project files, the platform runs the configured steps and checks, and at designated points you can review the result, answer a question, or request changes.

Human Guided SDLC stands for a software development lifecycle guided by people. Your team decides which stages a task goes through and where human involvement is needed. The stages and required approvals depend on the workflow and run settings.

## What the platform is for

Working on a task involves giving the person or agent doing the work enough context, agreeing on the result, checking changes, and saving them to the project. HG SDLC connects these activities into a workflow your team can prepare once and use for subsequent tasks.

For example, a team can configure a workflow for fixing bugs, adding tests, updating documentation, or making a small feature change. For each workflow, the team chooses agent instructions, validation commands, and approval points. The scenarios available to you depend on what has been prepared in your installation's catalog, the collection of available workflows and their components.

Each run brings together the task description, execution progress, file changes, check results, and participant decisions. This helps you understand what is done, where a question arose, and what needs reviewing before you accept the result.

## Who HG SDLC helps and how

- **People requesting work:** describe the expected behavior, start an available scenario, and check whether the result meets the intended goal. For example, a product owner can use a prepared product workflow. Involve a developer to assess code quality and technical risks.
- **Developers:** delegate code changes to an agent, inspect the changes and test results, provide specific feedback, or edit files manually when that action is available.
- **People configuring the team's workflows:** prepare reusable processes, project rules, agents, and connections so participants can start tasks with agreed settings.

The actions you see depend on your [role and project access](roles.md). Different people can handle platform setup and day-to-day task execution.

## How a task moves through the platform

1. **Describe the task.** Choose an available project and scenario, and describe what needs to change.
2. **Start the workflow.** This workflow is called a **Flow**: predefined steps for agent work, checks, and human participation. A specific execution of a Flow is called a **Run**. It has its own parameters, status, and history.
3. **Follow progress.** The platform prepares a **Workspace**, a working copy of files for that run, and gives the agent the task and project settings. The agent performs its steps, while commands included in the Flow check the result. The run view shows the current step, logs, changes, and generated documents or other files, called **artifacts**.
4. **Respond when your input is needed.** A point for requesting information or approval is called a **Human Gate**. It lets you clarify requirements or review a prepared result. At an approval step, you accept the work or describe what needs changing. Manual editing depends on the Gate's state and your permissions.
5. **Check the outcome.** After the workflow completes successfully, the platform sends changes to Git, the system that stores project files and their version history. The publication method is selected when starting the run. Check both the work itself and its publication status.

Flows have versions: your team can change a workflow for future tasks, while each Run retains information about the components and parameters it used. This history helps explain execution, although identical settings do not guarantee identical AI responses on a repeat run.

## Example: add a guide to a project

A small task with a clear result is a useful first exercise. In the [tutorial](journeys/first-project.md), the agent is asked to create a file named `hello-hgsdlc.md` describing the project and check that the file exists.

You start a prepared Flow in a test repository, a store of project files set aside for learning. This example uses a mode that requires a human response at every Gate. The agent creates the file, a configured command checks its presence, and you read the text at the approval step. Checking that a file exists confirms only its presence; you assess its contents.

If the text is incomplete, your feedback could be: “Add who this project is for and explain the user's first step.” Review the new version after rework. Once the workflow completes successfully and the changes are pushed, the file appears in a separate working branch, a version of the project for this task. This tutorial does not create a pull request automatically.

For your own task, choose a suitable Flow and checks beforehand: the tutorial verifies the connection and approval process, rather than the quality of an arbitrary software change.

## Where you control the result

The run view (**Run Console**) shows which step is executing, what the agent or validation command reported, and which files changed. If the workflow is waiting for a person, open the current Gate and respond. If a step failed, inspect its message; available recovery actions depend on the error, the run state, and your role.

A Human Gate requires a response only when the selected [approval mode](capabilities/human-gates/gate-processing.md#gate-modes) requires one. Some modes skip selected Gates or all Gates. To review every Gate, choose `require_all_gates`; the Flow must also contain the approval points you need.

Accepting a step's result does not grant prior permission for every agent command. Validation commands detect the problems they are designed to check, while team members assess the result and the quality of the changes. [Manual editing](capabilities/human-gates/human-takeover.md) lets you change files at a Gate that supports it; those changes also need checking.

## What you get at the end

- **Project changes:** code, documentation, or other files requested by the task and permitted by the Flow.
- **Execution records:** step states and attempts, logs, results of configured checks, and approval decisions. Working files remain available for viewing until the Workspace is cleaned up.
- **A Git publication result:** a separate working branch, changes pushed to a selected branch, or a **Pull Request**, a request to review and merge changes. The outcome depends on the publication mode, connection permissions, and Git hosting support.

Sending changes to Git does not itself merge them into the main project version or deploy the application. Your team's rules govern those actions. If the work completed but the push failed, the publication status helps distinguish that situation from a workflow failure; see [publishing results](journeys/publish-result.md).

## What needs to be ready before you start

If your team already has HG SDLC, obtain its address, an account, and project access from your administrator. Ask which scenario to use for your first task. You do not need to install a server yourself when your team has already prepared the environment.

To run AI tasks, the installation needs a connected agent with model access, a project repository, and a compatible workflow catalog. An administrator or another authorized team member prepares these settings.

An **AI coding agent** is a program that reads and edits files and uses a model to carry out a task. HG SDLC organizes its work through a Flow. Project rules describe team requirements; **Skills** contain reusable instructions, **Subagents** configure specialized assistants, and **MCP** connects additional tools and data sources. Their selection depends on project, catalog, and workflow settings. For your first run, you only need to know which prepared scenario to choose.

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
- [Release notes 2.1](../../releases/release-notes-2.1.0.md) — the release 2.1 notes linked in the README; this handbook targets version 2.2.0.
- [Contributing](../../../CONTRIBUTING.md).
- [Building the handbook and publishing to GitVerse Pages](publishing.md).

Build and test commands are listed in the [project README](../../../README.md#разработчикам).

## Capabilities and boundaries

AI can make mistakes, and a successful command confirms only what that command checked. Before accepting a result, verify that it meets the task requirements; use your team’s tests and code review practices for code changes.

A Run’s working copy is separate from other runs, but it does not by itself restrict the agent process’s operating system permissions. An administrator remains responsible for the execution environment. Code and task text may be sent to the selected agent and model provider, so consider this when choosing the data you work with. See [limitations and data handling](limitations.md) for details.

## Documentation version

- Handbook revision date: **September 28, 2026**.
- Target product version: **2.2.0**.
- Baseline for capability descriptions: tag **`v2.2.0`**, commit **`ee2b155d`**.
- Release branch: **`release/2.2.0`**.

Feature availability depends on your role, settings, and installed agents. For a build with changes after the release, also check its tag or commit. Check the contents of published releases on [GitVerse releases](https://gitverse.ru/kakvsbere/hgsdlc/releases).

## Project and feedback

- [Project README](../../../README.md) — the source for this page's platform description, installation methods, and agent table.
- [Source code on GitVerse](https://gitverse.ru/kakvsbere/hgsdlc).
- [Project issues](https://gitverse.ru/kakvsbere/hgsdlc/tasktracker) — include the version, reproduction steps, and a log with secrets removed.
- [Apache 2.0 license](../../../LICENSE).
