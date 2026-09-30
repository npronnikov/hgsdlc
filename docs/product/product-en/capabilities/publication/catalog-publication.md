---
key: capabilities/publication/catalog-publication
title: Catalog approval and publication
group: Publication
order: 23
status: implemented
last_updated: 2026-09-25
id: PUB-001
domain: publication
---

# Catalog approval and publication

Once a Flow, Skill, or Subagent has been verified, publish its version to make it available for production Runs. The process depends on the catalog scope: a team version and a shared organization version follow different paths.

## Who can use it

`ADMIN` and `FLOW_CONFIGURATOR` submit versions, view the queue, and make decisions.

## How it works

1. Complete the draft version and submit it for publication.
2. For the `team` scope, use direct publication by an operator. For `organization`, submit an approval request.
3. If synchronization with the Git catalog is configured, the platform prepares the required commit, branch, or Pull Request operations.
4. An operator reviews the request and accepts or rejects the version.
5. After successful publication, the new version appears in launch forms.

## Things to consider

- Rejection records the decision and does not make the version available to production Runs.
- A failed job appears in the queue and can be retried after the cause is resolved.
- After a failure, refresh the queue and check the request state before submitting a decision again.
- If an error occurs, check the status of the specific version being published in the queue; after resolving the cause, retry its publication.

## Parameters and result

- Parameters: draft version, publication data, and operator decision.
- Result: a published/rejected version and publication job history.

## Where to find it

- In the application: `/requests`.

For details on scopes and publication channels, see [Catalog scopes](../../../../user-guide/team-setup/scopes.md) and the [publication guide](../../../../user-guide/flow-authoring/publishing.md).

## Further reading

- [Catalog versioning](../catalog/catalog-versioning.md)
- [Platform connections](../integrations/platform-connections.md)
