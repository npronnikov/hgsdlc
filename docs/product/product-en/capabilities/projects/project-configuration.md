---
key: capabilities/projects/project-configuration
title: Project rules, commit settings, and templates
group: Projects
order: 12
status: implemented
last_updated: 2026-10-25
id: PRJ-002
domain: projects
---

# Project rules, commit settings, and templates

Write down the rules your agent needs to know about the project: how to build the code, which checks to run, and which style to follow. Commit message and Pull Request templates, and authorship of gate approval commits, are also configured here.

The agent receives the rules as instructions. If a condition must be checked, add the corresponding command or contract to the Flow.

## Who can use it

- Platform operators configure all parameters.
- `TEAM_MEMBER` can edit rules for their team's projects.
- `PRODUCT_OWNER` can view the project but cannot edit rules, publication templates, or commit authorship.

## Before you begin

- The project exists and is accessible to the user.
- The user opens the project settings.

## How it works

1. Open the project settings and select a rules template for your agent, or write the rules yourself.
2. Specify build and check commands, details of the project structure, and requirements for changes.
3. Save the rules. In “Commit settings,” configure the templates and gate approval commit authorship.
4. Create a new Run to check the project rules. It receives a snapshot of those rules; existing Runs retain their previous rules. Publication templates are selected when publication is attempted.

## Publication templates

The application ships six default templates: commit messages for publication, gate approval, takeover, and failure snapshots, plus the PR title and body. Until a project saves its own set, all six packaged templates are used. The failure snapshot template is used when saving a failed run to `failure/<runId>`; it provides `run`, run parameters via `env["KEY"]`, `repository.alias`, and `snapshot.operation_id`, `snapshot.source_head`, and `snapshot.node_id`.

Saving replaces the complete set. The six values are stored as one project record in the shared database and do not depend on the workspace location. After confirmation, the “Restore all default templates” button removes all six project values, so the current packaged templates apply again. The interface warns that confirming a reset may discard unsaved editor changes.

Filesystem overrides from previous versions are neither imported nor used. The application does not modify or delete those legacy files. To restore their values, save a complete set again in project settings.

## Gate approval commit authorship

Open “Authorship” under “Commit settings” and select a mode for the project:

- **Technical user** — the original behavior: the Local Git name and email are both Git author and Git committer.
- **Platform user** — the person who approved the gate becomes Git author as `login <login@hgsdlc.com>`. The Local Git technical user remains Git committer because the platform executes the commit command. Underscores are allowed in the login and generated email.

This setting applies only to commits made after gate approval, including approval during takeover completion. The author is set for that specific `git commit` command; the platform user's identity is not written to the working repository's persistent `git config`. A changed mode applies to subsequent approvals. Repeating an approval already completed does not create another commit or change its author or committer.

The `Approved-By` line in the approval commit message names the person who approved the gate in either mode. For a review cycle, it names the person who initiated that approval, rather than the system executor. For automatic approval without a person, both Git roles use the technical user and the line reads `Approved-By: benchmark-system`.

Set the effective technical name and email under the shared **Local Git** settings. An unsaved value falls back to the shipped name `hgsdlc` or email `hgsdlc@sdlc.com`, respectively. These settings are also used for branch sync, checkpoint, and publication commits. The takeover entry snapshot, publication commits, agent commits, and existing commits are unaffected by the gate authorship setting.

New logins contain 1–64 ASCII letters and digits, with `.` and `_` allowed between letters or digits. Spaces, other special characters, and consecutive separators are rejected. New logins are stored in lowercase. Existing accounts are not renamed and can still sign in; if an older login cannot form a Git email, approval in platform user mode fails before the first commit. The persisted technical identity keys are now `git.local_identity.name` and `git.local_identity.email`; the API fields `local_git_username` and `local_git_email` remain unchanged.

## Things to consider

- An unsupported agent type for a rules template is rejected.
- Empty rules are allowed if the Flow and project policy do not require them.
- Rules are captured when a Run is created. After changing them, check the rules in a new Run. All commits and PRs in one publication attempt use one template set; a new attempt reads the set again.

## Parameters and result

- Parameters: rules text and agent type, publication templates, gate approval commit authorship mode.
- Result: saved project context for new Runs.

## Permissions

`PRODUCT_OWNER` cannot edit rules. Publication templates and commit authorship can be edited by platform operators and authorized team members, except `PRODUCT_OWNER`.

## Where to find it

- In the application: `/projects/{projectId}/settings`.

Autonomy is assessed separately in [Analytics](../observability/analytics.md). These are metrics of human participation and Flow execution; this page has no setting for an allowed level of autonomy.

## Further reading

- [Workspace, code, and artifacts](../artifacts/workspace-code-artifacts.md)
- [Publishing results](../publication/run-result-publication.md)
- [Workspace Initialization](../../../../spec/execution/workspace_initialization/spec.md)
- [Workspace Initialization technical design](../../../../spec/execution/workspace_initialization/design.md)
