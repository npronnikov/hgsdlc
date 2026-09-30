---
key: capabilities/catalog/catalog-versioning
title: Catalog versioning and lifecycle
group: Catalog
order: 14
status: implemented
last_updated: 2026-09-25
id: CAT-002
domain: catalog
---

# Catalog versioning and lifecycle

Edit a new version as a draft, verify it, and then publish it. Existing Runs retain their component versions. This helps you understand exactly what was executed, although the model's response may differ when you run it again.

## Who can use it

`ADMIN` and `FLOW_CONFIGURATOR` can create versions, edit drafts, deprecate versions, and submit and process publications.

## How it works

1. Create a draft of a new entity or version.
2. Make and verify your changes. Existing Runs are unaffected.
3. Submit the version for publication: an operator can publish a `team` version directly; an `organization` version requires approval.
4. After successful publication, select the new version when launching a Run. Synchronization with the Git catalog depends on the configuration.
5. If a version is no longer suitable for new tasks, mark it as `deprecated`. Its history is preserved.

## Things to consider

- A draft can be deleted before it becomes a published version.
- Rejection preserves the reason and lets you correct the new version.
- A failed publication job can be retried without creating a duplicate publication.
- Concurrent decisions and repeated jobs are protected against duplicate execution.

## Parameters and result

- Parameters: stable ID, semantic version, content, and publication data.
- Result: an entity version with lifecycle, approval, and publication statuses.

## Permissions

Catalog viewing is available more broadly than editing. Saving, deleting a draft, deprecating a version, and making publication decisions require a platform operator role.

## Where to find it

- In the application: catalog editors and `/requests`.

## Further reading

- [Catalog](catalog-items.md)
- [Catalog publication](../publication/catalog-publication.md)
