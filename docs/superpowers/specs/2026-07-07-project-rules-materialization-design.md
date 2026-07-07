# Project Rules Materialization Design

Date: 2026-07-07
Status: approved with route-based project rules editor

## Goal

Replace the existing flow-level rules catalog and runtime `rules_policy` behavior with project-owned rules materialization. Rules become a project attribute with explicit materialization policy, while agent workspace quarantine for `.{agent}/` directories remains in place.

## Scope

This iteration implements the full change set in one pass with intermediate commits:

1. Runtime cleanup
2. Rules catalog and flow reference cleanup
3. Project rules model, runtime bootstrap materialization, frontend project rules route, Liquibase, and seed content cleanup

No backward migration of legacy rules data is included. Existing rules catalog content and `rule_refs` links are removed without automatic transfer.

## Target Behavior

### Project rules model

Projects gain two new attributes:

- `rules_markdown`
- `rules_materialization_policy`

`rules_materialization_policy` uses a new enum:

- `PROJECT_DEFINED`
- `REPO_DEFINED`

Default policy is `REPO_DEFINED`.

### Project rules editor UI

Project rules are edited on a dedicated page at `/projects/:projectId/rules`, not in a modal.

- entry point remains the three-dots menu on the project card
- the page keeps the current split-view interaction pattern used by the existing rules editor
- the main editing surface remains two panels: markdown editor on one side and rendered preview on the other
- the page edits project-owned rules data, not catalog rules entities

### Project rules role model

Project rules use a stricter permission model than generic project viewing:

- `ADMIN` can view and edit
- `FLOW_CONFIGURATOR` can view and edit
- `TEAM_MEMBER` can view and edit for projects in their team
- `PRODUCT_OWNER` must not have access to the project rules page and must not be able to save project rules

Because the current generic project update path is broader, project rules require a dedicated backend authorization path rather than reusing the unrestricted project PATCH contract.

### Rules file selection

Rules are materialized into the file selected by the current global runtime coding agent:

- `claude` -> `CLAUDE.md`
- `qwen` -> `QWEN.md`
- `gigacode` -> `GIGACODE.md`
- `codex` -> `AGENTS.md`

This mapping becomes a shared utility so runtime bootstrap and frontend project rules route use the same contract.

### Runtime materialization

Project rules are materialized once per run during workspace bootstrap, immediately after checkout.

- `PROJECT_DEFINED` with non-blank `rules_markdown`: overwrite the agent rules file in the project root
- `REPO_DEFINED`: do nothing
- blank `rules_markdown`: do nothing

The materialized rules file remains in the working tree and is eligible for publish commits unless the repository already ignores it.

### Quarantine behavior

`AgentWorkspaceQuarantineService` continues to quarantine only the agent workspace directory such as `.claude/`, `.qwen/`, `.gigacode/`, `.codex/`.

It no longer:

- reads `rules_policy`
- quarantines markdown rules files
- clears runtime rules git exclude blocks

### Removed behavior

The following behavior is removed:

- rules catalog domain, application, REST, persistence, publication branches, and templates
- flow-level `rule_refs`
- runtime flow rules materialization in `CodingAgentPort`
- runtime settings `rules_policy`
- runtime rules git exclude management
- benchmark rule artifact support
- frontend Rules catalog pages, flow linked-rules UI, settings rules policy UI
- `docs/aidlc/rules/*`

## Implementation Shape

### Commit 1: runtime cleanup

Changes:

- add minimal project domain support required for runtime materialization: `ProjectRulesMaterializationPolicy`, `Project.rulesMarkdown`, `Project.rulesMaterializationPolicy`
- remove `rules_policy` from settings services, REST DTOs, and normalizers
- simplify `AgentWorkspaceQuarantineService` to only quarantine `.{agent}/`
- remove `RuntimeRulesGitExclude`
- remove flow rules materialization and init/rules-policy branches from `CodingAgentPort`
- remove rule-path audit contract from runtime invocation context and audit payloads where it only existed for flow rules
- add project rules materialization in `RunWorkspaceBootstrap`
- add shared agent rules filename utility

Primary tests:

- quarantine tests covering `.{agent}/` preservation only
- bootstrap tests covering `PROJECT_DEFINED`, `REPO_DEFINED`, blank rules, and agent-to-file mapping
- runtime audit and execution tests updated for removed `rule_refs` and `rules_path`

### Commit 2: catalog cleanup

Changes:

- remove rules catalog packages across domain, application, adapters, persistence, and bootstrap wiring
- remove `rule_refs` from flow domain, parsing, validation, REST, publication, and seed upsert logic
- remove publication `RULE` branches
- remove benchmark `ArtifactType.RULE` and dependent logic
- delete seed rules content and strip `rule_refs` from `docs/aidlc/flows`

Primary tests:

- flow parser/service/controller tests with no `rule_refs`
- publication tests with no rule branches
- benchmark tests with skills/flows only
- catalog scan/upsert coverage for cleaned seed content

### Commit 3: project rules model and route UI

Changes:

- add Liquibase migrations for project fields and cleanup of legacy rules artifacts
- expose project rules fields through project commands, results, service validation, and REST mapping
- add project rules page at `/projects/:projectId/rules`
- add project-card overflow action that navigates to the project rules page
- preserve the existing two-pane editor and preview interaction pattern on the new page
- remove frontend rules pages, routes, settings rules policy, benchmark rule UI, and linked-rules flow editor pieces

Primary tests:

- project service/controller tests for create/update/get with rules fields
- PATCH semantics where `null` means no change
- frontend tests updated for removed routes and rules UI
- frontend build verification

## TDD Execution Strategy

Implementation follows strict red-green-refactor by slice:

1. Add or update tests for the current slice
2. Run the focused tests and confirm failure for the intended reason
3. Implement minimal production changes
4. Re-run focused tests to green
5. Refactor while staying green
6. Commit the slice after verification

No production code is added ahead of the failing test for that slice.

## Risks and Controls

- Snapshot churn in runtime tests: update snapshots only after verifying payload changes are intentional
- Quarantine regressions: keep tests focused on preserving and restoring `.{agent}/` contents
- Publish semantics for rules files: cover ignored and non-ignored rules file cases where practical
- Partial project updates: ensure rules PATCH does not wipe unrelated project fields
- Large removal scope: keep commit boundaries aligned to runtime cleanup, catalog cleanup, and project/UI addition

## Verification

Minimum verification before completion:

- focused backend tests for each red-green slice
- full backend `./gradlew test`
- targeted frontend tests impacted by route and project rules changes
- frontend `npm run build`

## Out of Scope

- migrating legacy rule records into projects
- project-specific coding agent selection
- preserving rule artifact support in benchmark
- compatibility layer for old Rules pages or API endpoints
