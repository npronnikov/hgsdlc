---
key: journeys/publish-result
title: "Journey: publishing a result"
group: User journeys
order: 6
status: active
last_updated: 2026-10-06
---

# Journey: publishing a result

Once changes have been reviewed, make sure they reached Git. Successful execution of steps and successful publication are separate stages: for example, an agent may finish the task while the Git server rejects the branch push.

## Before you begin

For normal publication, the necessary steps and approvals required by the run mode must be completed, and the Run must not be canceled. Check that the SCM connection has permission to push changes, the working branch name is available, and an appropriate publication mode is selected.

## Choose the result

| Mode | What appears in Git |
| --- | --- |
| Branch (`branch`) | A separate working branch containing the changes. |
| Direct push (`direct_push`) | Changes directly in the selected branch. |
| Pull Request (`pr`) | A working branch and a request to merge it into the target branch, if the SCM supports PR creation. |
| No publication (`local`) | A final local commit in the Run Workspace without push or PR/MR creation. |

For your first attempt, Branch mode and a test repository are convenient. Flow Debug also uses `branch`. Choose No publication when the Flow results do not need to be sent to a remote repository. Workspace preparation still uses the project's SCM connection; local results remain available until Workspace cleanup under the current rules.

## Check publication

1. Open Run Console and check the publication status of each repository.
2. If successful, go to your Git hosting service: check the branch, commits, and, for PR mode, the created Pull Request. For No publication, check the Completed without publication outcome and the local commit SHA in Run Console.
3. If outgoing webhooks are configured, check the notification delivery history for the external system.
4. If publication failed, read the error. Common causes include access permissions, an unavailable SCM, branch conflicts, or a push restriction on the Git server.
5. Fix the cause and retry publication for a Run in `PUBLISH_FAILED`. You do not need to execute the Flow steps again.

A publication error does not, by itself, delete working files, but configured cleanup may remove them later. Once cleanup has run, those files can no longer be pushed from the Run. When working with multiple repositories, check each one: some changes may have reached Git before the failure.

Pushing a branch or creating a Pull Request does not mean merging changes or releasing the product. Checks, merging, and deployment follow the target repository's rules.

## If the Run itself failed

Force publish is a separate action for sending work already completed in `FAILED`. It is available only when server-side conditions are met. Review the changes before pushing: a failed Flow does not confirm that the result is ready. [Force publish conditions](../capabilities/publication/run-result-publication.md) are described separately.

## Further reading

- [Publishing Run results](../capabilities/publication/run-result-publication.md)
- [Platform connections](../capabilities/integrations/platform-connections.md)
- [External API and webhooks](../capabilities/integrations/webhooks-external-api.md)
- [Run Console and audit](../capabilities/observability/run-observability.md)
