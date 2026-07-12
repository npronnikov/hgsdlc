# Remove Primary Repository Flag Design

## Goal
Remove `primary_repo` from the repository model and replace implicit "main repository" behavior with explicit repository selection at launch time.

## Requirements
- Existing projects migrated to `project_repositories` must keep alias `main`; the existing migration stays compatible.
- New project repositories use safe, non-empty, unique aliases. The alias may be derived from the Git URL and edited by the user.
- `project_repositories.primary_repo` and `run_repositories.primary_repo` are removed from the data model.
- A single-repository flow launched against a project with multiple repositories must select exactly one repository alias.
- A multirepository flow launched against a project with multiple repositories continues to use flow alias mapping. Runtime snapshot paths are stored as `<selectedAlias>/path`.
- A single-repository flow runtime snapshot stores project paths as `<selectedAlias>/path`, where `selectedAlias` is the single selected launch repository.
- Old projects and old runs that used `main` continue to work through compatibility fallback, not through a persisted primary flag.

## Current State
`project_repositories` stores current project repository configuration. `run_repositories` stores an immutable launch snapshot with selected repository aliases, URLs, branches, work branch, base head SHA, and publish state. Both tables currently include `primary_repo`.

Several backend services already use `run_repositories` as the runtime source of truth, but some code still treats `alias == "main"` or `primary_repo == true` as the default repository. Frontend project creation and launch screens also special-case `main`.

## Target Model
Repository selection becomes explicit:

- Project configuration lists available repositories.
- Run creation chooses repositories.
- Single-flow run must choose exactly one repository.
- Multirepo-flow run chooses one or more repositories and maps flow aliases to selected aliases.
- Runtime services use `run_repositories` rows, not a primary flag, to decide which repositories exist in a run.

Legacy single-repository fields remain for backward compatibility:

- `projects.repo_url`
- `projects.default_branch`
- `runs.target_branch`
- `runs.base_head_sha`

For new runs, these fields mirror the first selected repository only as legacy compatibility values. Consumers that need repository-specific behavior must use `run_repositories`.

## Data Flow
Project create/update:

1. UI builds repository rows.
2. Alias defaults from repo URL when empty.
3. Backend validates alias safety and uniqueness.
4. Backend saves all rows without any primary marker.
5. `projects.repo_url` and `projects.default_branch` mirror the first normalized repository row for legacy API compatibility.

Run create:

1. Backend resolves project repositories by requested aliases.
2. For single-flow, resolved aliases must contain exactly one alias.
3. For multirepo-flow, resolved aliases must cover alias mapping targets.
4. Backend persists selected rows to `run_repositories`.
5. `runs.target_branch` and `runs.base_head_sha` mirror the first selected run repository for legacy consumers.

Runtime path resolution:

- If `run_repositories` exist, repository roots are `runRoot/<alias>`.
- Single-flow project paths normalize to `<selectedAlias>/path`.
- Multirepo-flow mapped paths normalize to `<selectedAlias>/path`.
- If `run_repositories` do not exist, fallback uses legacy `main` behavior and existing root `.git` detection.

## Error Handling
- Project repository alias is required and must match `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`.
- Alias values must be unique per project.
- Run launch with no selected repository fails.
- Single-flow launch with more than one selected repository fails.
- Multirepo launch with a missing alias mapping target fails.
- Runtime project paths that escape the selected repository root fail with `PATH_POLICY_VIOLATION`.

## Testing Strategy
- Backend unit tests cover repository normalization without `primary_repo`.
- Backend run lifecycle tests cover single-flow explicit alias selection and multirepo alias mapping without `main`.
- Backend path resolver tests cover `<selectedAlias>/path` and legacy `main/path`.
- Persistence tests cover schema without `primary_repo`.
- Frontend tests cover alias derivation/editing and launch payloads without forced `main`.
- Build verification runs `cd backend && ./gradlew test` and `cd frontend && npm run build`.
