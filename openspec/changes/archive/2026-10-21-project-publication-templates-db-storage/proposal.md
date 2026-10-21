# Proposal

## Why

Project-specific publication templates are currently stored under the configured workspace root, which makes them instance-local, detached from the project lifecycle, and unsuitable for multiple backend instances. They need durable project-scoped persistence while retaining the packaged classpath templates as the system defaults.

## What Changes

- Store one complete set of four publication templates per project in the database, with the project identifier as both primary key and cascading foreign key.
- Resolve effective templates atomically: use all four project values when a database row exists, otherwise use all four current classpath defaults.
- Keep the existing full-set `GET` and `PUT` REST contracts and add an authorized, idempotent `DELETE` operation that removes the project row and returns the current defaults.
- Validate all four templates before an atomic save and retain the existing FreeMarker syntax and runtime rendering contexts.
- Resolve one effective template set per publication attempt so its commit and pull-request content cannot mix values from concurrent updates.
- Add a project-settings action that explicitly confirms and restores all four templates, protects unsaved or cross-project editor state from stale responses, and reports success or failure.
- **BREAKING** Existing filesystem overrides are not imported or consulted after this change. They remain on disk untouched, and affected projects fall back to packaged defaults until a complete set is saved to the database.
- Document database-backed project overrides and the all-template reset behavior in Russian and English product documentation.

## Capabilities

### New Capabilities

- `project-publication-templates`: Defines effective publication-template resolution, atomic project persistence, validation, authorization, publication consistency, and the user-visible full-set reset workflow.

### Modified Capabilities

None.

## Impact

- Database schema and Liquibase changelog: new `project_publication_templates` table with a one-to-one project key, audit timestamps, and optimistic-lock version.
- Backend domain/application/persistence layers: new entity, repository port, JPA adapter, transactional service behavior, and removal of the filesystem store dependency.
- REST API: existing `GET`/`PUT /api/projects/{projectId}/publication-templates` behavior is preserved; `DELETE` is added with the same edit authorization as `PUT`.
- Publication runtime: run publication uses a single effective template snapshot per attempt; human-approval commits continue to resolve through the same service.
- Frontend project settings: API, hook state, confirmation UI, localization, and tests for reset and stale asynchronous responses.
- Operations: no file-to-database migration or cleanup is performed; shared backend instances rely on the common database.
- Verification and documentation: backend persistence/service/controller/runtime coverage, frontend interaction coverage and type checking, and matching RU/EN product docs.
