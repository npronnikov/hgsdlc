# run-without-remote-publication Specification

## Purpose

Позволяет запускать Flow, результаты которых должны оставаться в рабочем окружении Run, с финальным локальным коммитом и без отправки изменений в удалённый репозиторий.

## Requirements

### Requirement: Select no publication for a normal or scheduled Run

The system SHALL offer an enabled «Без публикации» option in Russian and «No publication» in English for normal Run launch and for schedules, represented by the existing API value `local`. The system SHALL preserve the current `branch` default in both forms and existing options for the debug context.

#### Scenario: Choose no publication
- **WHEN** a user selects «Без публикации» in the normal Run launch form and submits valid launch parameters
- **THEN** the launch request contains `publish_mode=local`
- **AND** the created Run retains that mode

#### Scenario: Preserve default selection
- **WHEN** a user opens the normal Run launch form without a preselected publication mode
- **THEN** `branch` remains the default
- **AND** `local` is available as an explicit choice

#### Scenario: Choose no publication for a schedule
- **WHEN** a user selects «Без публикации» in the schedule form and saves the schedule
- **THEN** the schedule stores `publish_mode=local`
- **AND** every Run started by the schedule uses that mode

#### Scenario: Preserve other launch contexts
- **WHEN** publication modes are requested for the debug context
- **THEN** the returned choices remain unchanged

### Requirement: Finish with local commits and no remote publication

The system SHALL preserve final local commit creation for valid Git workspaces of a Run using `local`. After successful finalization, the Run SHALL become `completed` with `publish_status=succeeded`, without publication push or PR/MR creation for any selected repository. The mode SHALL preserve the existing workspace preparation and SCM access requirements.

#### Scenario: Finalize a Git workspace
- **WHEN** all required Flow steps and gates succeed for a `local` Run with a valid Git workspace
- **THEN** the system creates the final local commit using the existing commit behavior
- **AND** the Run becomes `completed` with `publish_status=succeeded`
- **AND** the publication stage performs no push and creates no PR/MR

#### Scenario: Finalize multiple repositories
- **WHEN** a `local` Run finishes successfully with several valid Git workspaces
- **THEN** each selected repository receives its final local commit
- **AND** no selected repository is pushed or receives a PR/MR from the publication stage

#### Scenario: Preserve commit failure handling
- **WHEN** final local commit creation fails
- **THEN** the Run enters `publish_failed` with the existing error details
- **AND** retry follows the existing local finalization behavior without remote publication

#### Scenario: Preserve a workspace without Git
- **WHEN** a `local` Run reaches finalization and none of its selected workspaces is a Git worktree
- **THEN** final commit creation is skipped using existing behavior
- **AND** the Run completes without push or PR/MR

#### Scenario: Preserve partially missing Git workspaces
- **WHEN** a `local` Run reaches finalization and only some selected repositories are valid Git worktrees
- **THEN** finalization fails with the existing `WORKSPACE_REPOSITORY_MISSING` error
- **AND** no remote publication occurs

### Requirement: Explain the local result consistently

The system SHALL display «Без публикации» / «No publication» for `local` in user-facing mode labels and explain that final commits remain local without push or PR/MR. For a successfully completed local Run, the console SHALL show «Завершено без публикации» / «Completed without publication». These descriptions SHALL apply to existing and newly created local Runs without changing stored API values or status semantics.

#### Scenario: Display a completed local Run
- **WHEN** a user views a `local` Run with successful finalization in Russian or English
- **THEN** the console uses the corresponding completed-without-publication wording
- **AND** its explanation mentions the final local commit and absence of push and PR/MR
- **AND** the mode is not described as restricted to legacy Runs

#### Scenario: Display an existing local Run
- **WHEN** a user views an older Run stored with `publish_mode=local`
- **THEN** it remains readable with the updated local mode description
- **AND** its stored mode and statuses remain unchanged

### Requirement: Preserve local mode operational constraints

The system SHALL retain the existing prohibition on force publication for `local` Runs and existing workspace cleanup rules. User documentation SHALL describe `local` as available for new normal Runs, explain the retained local commit, and state that local results remain subject to workspace cleanup.

#### Scenario: Reject force publication
- **WHEN** a user requests force publication for a failed `local` Run
- **THEN** the request is rejected by the existing local-mode restriction
- **AND** force publication is not offered as available in the console

#### Scenario: Read mode documentation
- **WHEN** a user reads the publication capability or publication journey in Russian or English
- **THEN** «Без публикации» / «No publication» is described as an available choice for new normal Runs
- **AND** the text explains local commits, absence of push and PR/MR, and existing workspace cleanup rules
