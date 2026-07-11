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

No new branch override table is needed.

Selected repositories for a run are already stored as one-to-many rows in `run_repositories`. That table is the run-level repository snapshot:

- `run_repositories.run_id` links rows to the run;
- `run_repositories.project_repository_id` links back to the configured project repository;
- `run_repositories.alias` stores the selected repository alias;
- `run_repositories.target_branch` stores the effective branch for this run;
- `run_repositories.repo_url` and `work_branch` store the other per-run repository settings.

`run_repositories.target_branch` is always populated. If the user leaves an override blank, it receives `project_repositories.default_branch`. If the user provides an override, it receives that override. The system does not need to distinguish "default branch was used" from "explicit override was used" after launch; runtime needs the immutable effective branch snapshot.

## Error Handling

Run creation fails with validation error when:

- an override alias is not part of the selected repository set;
- an effective primary branch cannot be resolved;
- a branch value fails existing branch normalization rules.

## Testing

Backend tests cover:

- run creation without `target_branch` uses project repository default branches;
- repository branch overrides are stored as effective branches in `run_repositories.target_branch`;
- `runs.target_branch` stores the primary repository effective branch;
- legacy `target_branch` still works as primary fallback;
- new per-repository override wins over legacy `target_branch`;
- override for an unselected alias is rejected.

Frontend tests cover:

- `/run-launch` no longer renders the editable `Primary target branch` form field;
- launch payload omits `target_branch`;
- branch preview shows selected repositories and effective branches;
- branch override inputs produce `repository_branch_overrides`.
