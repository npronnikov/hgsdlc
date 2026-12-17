---
key: capabilities/publication/run-result-publication
title: Publishing Run results
group: Publication
order: 24
status: implemented
last_updated: 2026-11-09
id: PUB-002
domain: publication
---

# Publishing Run results

After the Flow graph completes successfully, HG SDLC creates a final commit and publishes according to the selected mode. Whether human review is required depends on the Human Gates and approval mode. You can get a separate working branch, a direct commit to the selected branch, a Pull Request, or keep the result locally with No publication. If only publication fails, you can retry it without executing the Flow again.

## Who can use it

- Users with access to the Run can view its publication status.
- `ADMIN` and `FLOW_CONFIGURATOR` can retry publication and save failure snapshots for Runs across all teams.
- `TEAM_MEMBER` performs these actions for Runs within their team.
- `PRODUCT_OWNER` views the result but does not manage Run publication.

## Before you begin

- For regular publication, the Run has completed the necessary steps and approvals required by its Run mode. A failure snapshot is a separate manual action for `FAILED` Runs.
- An appropriate publication mode is selected.
- The project has a configured SCM connection and available credentials.

## What the platform does

1. The runtime checks the final changes in each Run repository.
2. Creates a commit using the publication template.
3. Pushes according to the mode: publishes the working branch or pushes changes directly to the selected branch. No publication skips push.
4. In PR mode, creates a Pull Request targeting the destination branch.
5. Saves the result URL and publication status for each repository.
6. Completes the Run with the publication outcome and sends the related events.

Pushing changes to Git does not mean merging them or releasing the product. Further checks, merging, and deployment depend on the target repository's configuration.

## Things to consider

- New regular Runs support `branch`, `direct_push`, `pr` (where supported by the SCM), and No publication (`local`); Flow Debug always uses `local` and does not push the Run result to remote Git.
- No publication creates a final local commit in each Git repository of the Run without push or PR/MR creation. Workspace preparation continues to use the project's SCM connection under the existing rules.
- Local results remain in the Run Workspace until it is cleaned up under the current rules.
- Conflicts with a working branch already in use are checked before the agent starts; later, changes on the Git server may cause a push to be rejected.
- If a push is rejected as non-fast-forward, use the error message to check the divergence from the remote branch.
- Publication across multiple repositories can have different statuses per repository; partial results are explicitly displayed.
- `publish retry` retries publication for `PUBLISH_FAILED` without restarting Flow steps.
- **Push to Git** is available when the Run is `FAILED`, its mode is not `local`, the Run directory exists and has not been cleaned up, and at least one selected repository has a `repoUrl`. The error code, publication state, failed node, and checkpoint do not affect availability. Enter a branch in the dialog or leave it blank to use `failure/<runId>`. Check the destination for each repository before confirming.
- The snapshot includes Git-tracked files and new non-ignored files from each selected repository, as well as changes committed to the Run work branch but not published (for example, approved at a gate). It is pushed to a separate remote branch without changing the work branch or its index. The next snapshot appends to that branch's history, keeping earlier SHAs reachable. It does not create a PR.
- For the first snapshot, when the saved Run baseline is available, "There are no file changes to save" means that each selected repository's content matches both the work branch `HEAD` and the Run baseline. Committed changes that differ from the baseline (for example, approved at a gate) also trigger a snapshot. In that case the last commit of the selected branch can be empty compared to its parent, so review the diff of the whole branch against the target branch.
- If a repository's baseline was not saved, is invalid, or is unavailable (including a read error or timeout), that repository retains the earlier check for uncommitted changes against `HEAD` only. Its committed changes alone do not trigger a snapshot; this limitation includes older Runs without a saved baseline. A repeat request after a successful push compares the content with the latest snapshot without reading the baseline; matching content means the changes have already been pushed.
- Each repository has its own result. Choosing **Push to Git** again for the same branch first retries earlier pending snapshots of this Run using their saved SHAs. If Git accepts an earlier snapshot, its files remain available in the branch history even if the workspace has changed. Run status, regular publication state, PR state, and node Retry eligibility do not change.
- Normal age or low-space cleanup may delete an unpushed local snapshot and disable Retry push. A snapshot already pushed to the selected remote branch remains in Git.
- Once the Workspace has been cleaned up, these files cannot be published; rerun the process.

## Parameters and result

- Parameters: working directory changes, publication mode, branching strategy, SCM, and templates.
- Result: a published branch, direct push, or Pull Request for each repository; for `local`, final local commits and files in the Workspace.

## Where to find it

- In the application: regular publication status and Retry publish, plus the separate failure-snapshot action in Run Console.

## Further reading

- [Result publication journey](../../journeys/publish-result.md)
- [Platform connections](../integrations/platform-connections.md)
- [External API and webhooks](../integrations/webhooks-external-api.md)
- Publication across multiple repositories is described in the [2.0 release notes](../../../../releases/release-notes-2.0.0.md).
