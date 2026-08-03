# SCM Provider-Only Publish Validation Design

## Problem

SCM credentials now live in reusable `scm_providers` records. Projects select a
provider through `projects.scm_provider_id`, and catalog publication selects one
through `catalog.scm.provider_id`. Run publication already uses these references
in several places.

Publish-mode availability and some execution paths still read the previous
global settings:

- `catalog.scm.provider`
- `catalog.scm.api_base_url`
- `catalog.scm.api_token`
- the related global Git username/password fields

This creates two sources of truth. In particular, Run Launch disables PR even
when the selected project's SCM provider has a valid API base URL and token.

## Decision

Use SCM provider records and their IDs as the only runtime source of SCM type,
API URL, username, and token.

- Project runs resolve credentials only through `project.scm_provider_id`.
- Catalog publication resolves credentials only through
  `catalog.scm.provider_id`.
- No runtime fallback reads the previous global SCM credential settings.
- No automatic data migration is added. Existing legacy rows remain in the
  settings table but are ignored, so the change does not destructively remove
  stored data.
- Installations without provider references must configure an SCM provider and
  assign it to the affected project or catalog before publishing.

## Publish Mode Availability

`GET /api/settings/publish-modes` becomes project-aware for non-debug contexts:

```text
GET /api/settings/publish-modes?context=run_launch&project_id=<uuid>
GET /api/settings/publish-modes?context=schedule&project_id=<uuid>
```

For `run_launch` and `schedule`:

- `branch` remains visible and enabled.
- `direct_push` remains visible and enabled.
- `pr` is enabled only when the selected project references an existing SCM
  provider whose API base URL and API token are nonblank.
- Before a project is selected, or when its provider is missing or incomplete,
  `pr` is returned disabled.

For `debug`, only `local` remains available and no project is required.

The publish-mode query carries `projectId`. A dedicated application-level
availability service resolves the project and delegates provider capability
checks to `ScmProviderUsageService`; controllers remain mapping and authorization
layers only.

The shared frontend hook accepts `projectId`, includes it in the request, and
reloads options when the project changes. Run Launch and Schedule pass their
selected project IDs. If the currently selected mode becomes disabled, the
existing fallback to the first enabled mode remains.

## Backend Validation

UI availability is advisory. Backend commands enforce the same provider-first
rule.

`ScmProviderUsageService` owns the common checks:

- a project has an SCM provider reference;
- the referenced provider exists;
- PR mode has a nonblank API base URL and API token;
- repository-specific Git authentication requirements are satisfied.

Run creation continues to validate the selected repositories through this
service. The global `CreateRunValidator.validatePublishModeAvailability` check is
removed because it reads catalog-level legacy settings and duplicates the
project validation.

Schedule create and update validate their selected project's provider and PR
capability before persistence. Scheduled execution still performs the normal
run validation, protecting against credentials being removed after the schedule
was created.

## Runtime Publication Paths

All execution paths resolve credentials from provider records:

- Run branch push and direct push resolve the provider through the run's
  project, including HTTPS authentication headers.
- Run PR creation continues to resolve the provider through the run's project.
- Catalog clone/push/PR creation requires `catalog.scm.provider_id` and resolves
  its provider record without a legacy fallback.
- Catalog PR polling resolves the same catalog provider record before querying
  PR state.

Missing provider references or incomplete credentials produce explicit
validation/publication errors. Secrets remain server-side and masked in provider
configuration responses.

## Legacy API and Code Removal

The old global SCM credential fields are removed from active settings contracts
and implementation paths:

- runtime settings response;
- catalog settings request and update command;
- runtime settings assembly and persistence;
- global SCM getters/constants that no longer have consumers;
- the startup migration that copies the legacy Git password into the legacy SCM
  token setting;
- frontend settings state that reads the old response fields.

Global local-Git identity and unrelated SSH/certificate settings are outside
this change because the new SCM provider model does not replace them. Any old
SCM credential rows already present in `system_settings` are retained but unused.

## Error Handling

- Missing project/provider: report that an SCM provider must be assigned to the
  selected project.
- PR with incomplete provider: report that API base URL and API token are
  required for PR publishing.
- Missing catalog provider: report that a catalog SCM provider must be selected.
- A stale provider ID continues to use the existing not-found error.

The publish-modes endpoint returns PR as disabled for an absent or incomplete
project provider instead of failing the page load. Mutation endpoints return a
validation error.

## Testing

Implementation follows test-first development. Regression coverage will prove:

1. Run Launch enables PR when the selected project's provider is complete while
   all legacy global SCM settings are absent.
2. Changing to a project with an incomplete provider disables PR and replaces an
   invalid selection.
3. Schedule uses the same project-aware options and rejects an invalid PR
   configuration on create or update.
4. Run creation accepts PR based solely on the project provider and rejects a
   missing or incomplete project provider.
5. Run HTTPS push, run PR creation, catalog publication, and catalog PR polling
   use provider-record credentials rather than runtime legacy fields.
6. Runtime settings contracts no longer expose or accept the old global SCM
   credential fields.
7. Targeted frontend and backend suites pass, followed by the full backend test
   suite and frontend production build.

## Out of Scope

- Automatically creating provider records from legacy settings.
- Deleting legacy rows from `system_settings`.
- Changing supported SCM provider types.
- Changing credential encryption or secret storage behavior.
