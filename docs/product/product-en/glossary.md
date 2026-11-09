---
key: glossary
title: HG SDLC glossary
group: About
order: 3
status: active
last_updated: 2026-11-09
---

# HG SDLC glossary

For your first run, three concepts are enough: a **Flow** describes the workflow, a **Run** is a specific execution of it, and a **Gate** is a step for obtaining information or a human decision according to the approval mode. Refer to the remaining terms here as you work.

## Workflow and participants

| Term | Meaning |
| --- | --- |
| **Flow** | A versioned workflow graph with allowed loops: steps, transitions, expected results, checks, and approval points. |
| **Run** | One execution of a Flow for a project. It saves parameters, component versions, and information about execution and results. |
| **Result contract** | Requirements for a step's result: required artifacts and expected file changes. Checks are performed in the cases supported by the node type. |
| **Node — step** | One step of a Flow: agent work, command execution, approval, or another supported type. The UI may call it a node. |
| **Gate / Human Gate** | A Flow step for obtaining a human decision or information. The run waits for a response if the selected approval mode requires it. |
| **Human Input** | A Gate for obtaining missing information. |
| **Human Approval** | A Gate for reviewing a result: it can be accepted or sent back for rework. |
| **Rework** | A return from a Human Gate or AI Node to an allowed step with corrective instructions. Routes are defined in the Flow; settings determine whether workspace changes are preserved or rolled back. |
| **Human takeover** | The ability to fix working files yourself at a Gate, then return control to the workflow. |
| **Coding agent** | An external agent that reads instructions and works with code through the configured runtime. |
| **Product owner interface** | An experimental product owner interface for launching a prepared workflow from a task description and reviewing progress, results, and human decisions. |
| **Platform operator** | A user with the `ADMIN` or `FLOW_CONFIGURATOR` role. These roles manage workflows and the catalog; their administrative permissions differ. |

## Projects, catalog, and files

| Term | Meaning |
| --- | --- |
| **Project** | Repositories, rules, and publication settings grouped around a development task and an owning team. |
| **Alias** | A short repository name, such as `main` or `backend`. At launch, names from the Flow are mapped to project repositories. |
| **Catalog** | A shared registry of Flows, Skills, and Subagents that can be used in projects. |
| **Skill** | A versioned set of instructions and additional files for an agent. |
| **Subagent** | A description of a specialized agent, such as a code reviewer, which an AI node adds to its working context. |
| **Workspace — working directory** | A separate Run directory with copies of selected repositories and supporting files. It does not, by itself, isolate the process at the OS level. |
| **Artifact** | A saved step result: a document, data, or another file. Artifacts have versions and either `run` or `project` scope. |
| **Checkpoint** | A local Git snapshot before each AI or command node attempt in new Runs. Older Runs retain their checkpoint from the first entry into the node. It supports comparison, retry, and rollback during rework. |
| **Diff** | A comparison of files with their initial state or a checkpoint. |
| **Scope** | For the catalog, `team`/`organization` defines ownership and publication. For artifacts, `run`/`project` determines how the result is used. Scope does not replace permission checks. |

## Connections and publication

| Term | Meaning |
| --- | --- |
| **SCM provider** | A configured connection to a Git hosting service and its API: reading repositories, pushing branches, and creating Pull Requests. |
| **MCP server** | A server providing additional tools to an agent. An AI node references servers in the `mcp_refs` field. |
| **ACP** | Agent Client Protocol: the protocol used by the platform to communicate with an agent, including session management and model selection. |
| **Runtime** | The part of the platform that starts and coordinates Flow steps and agent processes. |
| **Runtime variable** | A value substituted into a step instruction during execution: `run.*`, `step[nodeId].*`, or `env.*`. |
| **Preflight** | A check of model availability and parameters before launch. If a model replacement is needed, the user confirms it. |
| **Catalog publication** | Moving a verified version of a Flow, Skill, or Subagent into a state available for normal runs. |
| **Run result publication** | Sending changes to Git: to a working branch, directly to the selected branch, or through a Pull Request. |
| **Pull Request (PR)** | A request to incorporate changes from one branch into another, created on the Git hosting service. |

## Comparison and analytics

| Term | Meaning |
| --- | --- |
| **Benchmark** | An experimental section for comparing models and Flow variants on the same tasks. |
| **Suite** | Tasks, execution variants, and their evaluation parameters. |
| **Cell** | The result of one “variant × task” pair, including its run and evaluation. |
| **Judge** | A method for evaluating results in Benchmark; it can be a separate Flow. |
| **Autonomy** | Metrics showing how much human involvement was planned and required in a workflow. The analytics section does not grant permissions to an agent. |

## How terms are used

The Russian version uses Russian names for Flows, Runs, Skills, Subagents, and Human Gates. In instructions, “step” means a Flow node, “working directory” means Workspace, and “rework” means returning work for revision. Exact field names, commands, and statuses are formatted as `code`.

Publishing the catalog, publishing a Run result, and publishing this handbook to GitVerse Pages are three different actions. The relevant sections always specify what is being published.
