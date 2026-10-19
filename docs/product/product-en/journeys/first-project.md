---
key: journeys/first-project
title: First workflow
group: Getting started
order: 4
status: active
last_updated: 2026-09-29
---

# First workflow: from a task to a Git branch

The goal is to add a small file to a test repository, complete approval, and see the result in Git. Start with a [working installation](../getting-started.md). Initial setup is performed by `ADMIN` or `FLOW_CONFIGURATOR`; creating users and teams is available to `ADMIN`.

## 1. Configure an agent

Install the CLI or ACP adapter for your chosen coding agent and authenticate it as the OS user that runs the backend. In `Settings → Runtime`, select the agent, load its default settings, and save them. Check that the model list can be retrieved.

Supported agents: Qwen, Claude, GigaCode, Codex, and OpenCode. Selecting an agent in the UI does not automatically install or authenticate it. Detailed connection commands are provided in the [agent guide](../../../user-guide/getting-started/coding-agents.md).

## 2. Connect SCM and the catalog

In Git/SCM settings, add a provider for your Git hosting service. GitVerse uses the compatible Gitea/GitVerse type. Credentials must allow reading the repository and pushing a test branch; store them in connection settings, not in the repository URL.

In `Settings → Catalog`, specify the [test catalog](https://gitverse.ru/kakvsbere/hgsdlc-catalog) and the branch for your chosen agent:

| Agent | Catalog branch |
| --- | --- |
| Qwen | `qwen` |
| Claude | `claude` |
| GigaCode | `gigacode` |
| Codex | `codex` |
| OpenCode | `opencode` |

Save the settings, import/restore the catalog, and check that Flows, Skills, and Subagents appear. Select a published smoke Flow compatible with your agent. The example's name and contents depend on the catalog branch.

## 3. Create a project

1. Create or select a team, then open Projects and create a project for that team.
2. Add a test Git repository that you have permission to push changes to.
3. Give it the alias `main` and an existing source branch — for example, `main`, if that is its name in your repository.
4. Select the corresponding SCM connection.
5. Add project rules: validation commands, style requirements, and restrictions on files containing secrets.

Rules are passed to the agent as instructions. Use Flow commands and contracts for mandatory checks; the rule text alone does not guarantee compliance.

## 4. Launch the Flow

In the technical launch form, select the project and a published smoke Flow. This tutorial is intended for a platform operator or team member with technical launch permissions. `PRODUCT_OWNER` uses the [separate procedure for the product owner interface](../capabilities/execution/run-launch.md#launching-through-the-product-owner-interface): that form does not offer `require_all_gates` and skips approval gates whose effective assignee is not PRODUCT_OWNER and human input gates without PRODUCT_OWNER in `allowed_roles`.

Map Flow aliases to project repositories. Select a source branch and a new working branch, for example `hgsdlc/hello-01`; use another available name when repeating the exercise. Select a model from the list, **Branch** publication mode, and the `require_all_gates` approval mode so that the workflow waits for a response at every Gate.

Enter the task:

> Add a small text file named `hello-hgsdlc.md` describing the project, and verify that it exists using a command.

Launch the workflow. If the model check suggests a replacement, review it and confirm a suitable option or correct the agent settings.

## 5. Review the result and make a decision

Monitor the graph and step log in Run Console. At Human Input, provide the requested information. At Human Approval, open the file changes, artifacts, and validation command result. Accept the result or submit specific feedback for rework.

The route depends on the selected Flow: its graph defines the approval points. After successful execution and publication, open the working branch on your Git hosting service and check that `hello-hgsdlc.md` exists. Branch mode does not automatically create a Pull Request.

## If the workflow stops

| Situation | Next step |
| --- | --- |
| No smoke Flow is available | Check the import, `published` status, and that the catalog branch matches the agent |
| The model is unavailable | Check Runtime and agent authentication on the backend machine |
| A Skill or Subagent is missing | Check dependency import and Flow validation |
| The Run is waiting for a person | Open the current Gate in Run Console or the approvals inbox |
| A command or artifact check failed | Read stdout/stderr and node diagnostics; fix the cause before retrying |
| Push failed | Check SCM permissions, the working branch, and publication status; for `PUBLISH_FAILED`, retry publication after fixing the cause |

Next: [managing execution](guided-development.md), [publishing a result](publish-result.md), [detailed diagnostics](../../../user-guide/reference/errors.md).
