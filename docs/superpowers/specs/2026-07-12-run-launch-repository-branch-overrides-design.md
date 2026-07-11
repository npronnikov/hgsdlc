# Run Launch Repository Branch Overrides Design

## Goal

`/run-launch` should treat target branches as repository-specific launch settings. The project already stores a default branch for each repository, so the main launch form should not require a single editable "Primary target branch" field.

## User Experience

The launch form removes the editable `Primary target branch` control from the main parameters. Users still see the effective branch selection in the preview for every selected repository.

The preview shows each selected repository with:

- repository alias;
- configured project default branch;
- optional per-run override;
- effective branch used by the launch.

Branch overrides are advanced options. Empty override input means "use the project repository default branch". Filled override input applies only to the current run and does not update the project settings.

## API Contract

`target_branch` becomes legacy and optional for run creation. New clients should not send it from `/run-launch`.

Run creation accepts a new optional field:

```json
{
  "repository_branch_overrides": {
    "main": "release/1.2",
    "backend": "hotfix/auth"
  }
}
```

Keys are repository aliases. Values are branch names for this run only.

Backend validation rejects overrides for aliases that are not selected for the run. Empty or blank override values are ignored.

## Branch Resolution

For every selected `ProjectRepositoryEntity`, backend resolves:

```text
effectiveBranch = repositoryBranchOverrides[alias] || projectRepository.defaultBranch
```

`RunRepositoryEntity.targetBranch` stores the effective branch for that repository.

`RunEntity.targetBranch` remains as the effective branch of the primary repository for compatibility with existing filters, indexes, and response fields.

If a legacy client sends `target_branch`, backend treats it as a primary repository override. If both `target_branch` and `repository_branch_overrides.main` are provided, the repository-specific override wins.

## Persistence Model

Effective branches and explicit overrides are stored separately.

`run_repositories.target_branch` stores the effective branch used by runtime for each selected repository. This value is always populated, whether it came from the project repository default branch or from a per-run override.

A new one-to-many table stores only explicit branch overrides:

```sql
CREATE TABLE run_repository_branch_overrides (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    project_repository_id UUID,
    alias VARCHAR(64) NOT NULL,
    branch VARCHAR(255) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_run_repository_branch_overrides_run_alias UNIQUE (run_id, alias)
);
```

This table records the user intent for the run. If an alias has no row in this table, runtime uses the corresponding `project_repositories.default_branch`. The table is not used as the runtime source of truth after launch; `run_repositories.target_branch` is the immutable effective branch snapshot used by workspace initialization, publish, and audit views.

## Error Handling

Run creation fails with validation error when:

- an override alias is not part of the selected repository set;
- an effective primary branch cannot be resolved;
- a branch value fails existing branch normalization rules.

## Testing

Backend tests cover:

- run creation without `target_branch` uses project repository default branches;
- repository branch overrides are stored in `run_repositories`;
- explicit repository branch overrides are stored in `run_repository_branch_overrides`;
- no override row is stored for repositories that use project defaults;
- `runs.target_branch` stores the primary repository effective branch;
- legacy `target_branch` still works as primary fallback;
- new per-repository override wins over legacy `target_branch`;
- override for an unselected alias is rejected.

Frontend tests cover:

- `/run-launch` no longer renders the editable `Primary target branch` form field;
- launch payload omits `target_branch`;
- branch preview shows selected repositories and effective branches;
- branch override inputs produce `repository_branch_overrides`.
