# Design

## Context

See [proposal.md](proposal.md) for motivation and [specs/project-publication-templates/spec.md](specs/project-publication-templates/spec.md) for the behavioral contract.

The backend currently loads four packaged FreeMarker templates from `backend/src/main/resources/runtime` and stores project overrides as four independent files beneath `<workspace_root>/.hgsdlc/project-settings/<project-id>/publication-templates/`. `ProjectPublicationTemplateService` is already the shared entry point for the REST API, run publication, human-approval commits, and assistant context. `RunPublishService`, however, resolves templates separately for commit text, PR title, and PR body.

The application follows ports-and-adapters boundaries: application services depend on repository ports, JPA adapters are registered in `PersistenceAdaptersConfig`, and `ArchitectureTest` prevents application code from importing adapter or persistence packages. Database changes use ordered Liquibase SQL includes and tests run on H2 in PostgreSQL mode. At planning time the changelog ends at `105-gate-general-discussions.sql`, so `106` is the next apparent number; implementation must recheck because migration numbering is shared.

The frontend loads and saves all four fields through `useProjectSettings`, renders them in one Ant Design form with Monaco-backed editors, and currently has a single shared `saving` flag. Existing load logic guards against a response from a previously selected project, but save/reset operations need equivalent protection and must not overwrite edits made while a request is pending.

## Goals / Non-Goals

**Goals:**

- Preserve one application-level source for all effective template reads while replacing only the project override storage mechanism.
- Make the persisted override an all-or-nothing aggregate with one row per project and transactional save/reset behavior.
- Keep existing `GET`/`PUT` payloads and FreeMarker rendering semantics stable while adding a full-set `DELETE` operation.
- Ensure one run publication attempt uses a stable template snapshot across every repository and PR operation.
- Make reset behavior explicit and protect the settings form from stale asynchronous responses and unintended loss of newer drafts.
- Provide persistence, service, controller, runtime, UI, and documentation coverage sufficient to enforce the contract.

**Non-Goals:**

- Importing, deleting, or otherwise managing existing filesystem overrides.
- Storing or editing packaged global defaults in the database.
- Supporting partial project overrides, per-template reset, run-level overrides, or flow-level overrides.
- Changing the FreeMarker syntax, supported variables, or render-time validation behavior.
- Adding a client-visible optimistic-lock version or preventing sequential last-write-wins saves from different clients.
- Changing public project archive semantics; archive retains associated template data, while physical project deletion triggers the database cascade.

## Decisions

### 1. Persist one aggregate row keyed by project

Create `project_publication_templates` with `project_id` as both primary key and foreign key to `projects(id) ON DELETE CASCADE`. Store the four templates as non-null `TEXT`, plus `created_at`, `updated_at`, and a non-null `resource_version` defaulting to zero for JPA optimistic locking.

One row models the product invariant directly: either the project has all four override values or it has none. A separate table keeps the project aggregate from accumulating large text columns unrelated to core project metadata and provides straightforward deletion/reset semantics.

Alternatives considered:

- Four nullable columns on `projects`: rejected because it widens a central table and permits accidental partial states.
- One row per template key: rejected because it requires grouping and transactional completeness checks on every read and makes partial data representable.
- A global defaults row in the database: rejected because packaged defaults are versioned application resources and are intentionally updated through releases.

Target schema (column names are part of the decision, so persistence and migration cannot drift):

```sql
--liquibase formatted sql
--changeset hgd:106-project-publication-templates
CREATE TABLE project_publication_templates (
    project_id UUID PRIMARY KEY REFERENCES projects(id) ON DELETE CASCADE,
    publish_commit_message TEXT NOT NULL,
    publish_pr_title TEXT NOT NULL,
    publish_pr_body TEXT NOT NULL,
    human_approval_commit_message TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0
);
```

The entity `ru.hgd.sdlc.domain.project.ProjectPublicationTemplates` maps this table with `@Id UUID projectId`, four non-null `TEXT` columns bound to the SQL names above, `Instant createdAt`, `Instant updatedAt`, and `@Version long resourceVersion`, following the naming and Lombok conventions of `domain/project/Project.java`.

The Liquibase filename and changeset number must use the next free sequence at implementation time. The attached plan's `103` is stale relative to the current changelog (it is already taken by `103-gate-role-review.sql`); the last include is `105-gate-general-discussions.sql`, so `106` is currently free but must be revalidated immediately before creation.

### 2. Add an application repository port and JPA adapter

Introduce a repository port in `application/project/port/out` that can find, save, and delete the aggregate by project ID. Implement it with a Spring Data JPA repository and adapter under `adapters/persistence/project`, then register exactly one port bean in `PersistenceAdaptersConfig`.

The service depends only on the port and domain entity. Persistence annotations stay on the existing domain/JPA model side in keeping with current repository conventions, while adapter imports remain out of the application layer.

Alternative considered: inject the Spring Data repository directly into `ProjectPublicationTemplateService`. This is rejected because it violates the established architecture boundary and would fail `ArchitectureTest`.

### 3. Resolve and mutate the set atomically in the service

Keep the four classpath resources loaded by `ProjectPublicationTemplateService`. A read performs one repository lookup: a present row maps to four project values and four `false` flags; no row maps to the four loaded defaults and four `true` flags. There is no per-field fallback.

For `PUT`, validate presence and FreeMarker syntax for all four values before mutating persistence. In one transaction, load or create the row, update all four fields and `updatedAt`, preserve `createdAt` for updates, and save it. For reset, delete by project ID in one transaction and return the effective defaults. Deleting an absent row is a successful no-op.

`resource_version` protects overlapping persistence transactions inside the server. The REST response does not expose it, so sequential client saves retain last-write-wins behavior.

Alternatives considered:

- Preserve independent file or column fallbacks: rejected because it violates full-set consistency and makes default flags mixed.
- Validate during or after persistence: rejected because a later invalid field could leave a partial or transiently inconsistent update.
- Add an ETag/version request contract: rejected as a larger compatibility change outside the approved scope.

### 4. Remove runtime dependence on filesystem overrides without cleanup

Delete the production filesystem store and all reads from `.hgsdlc/project-settings/.../publication-templates`. Do not scan, import, overwrite, or remove those files. Projects without a database row therefore use packaged defaults immediately after upgrade, even if old files exist.

This is intentionally a clean source-of-truth switch. Automatic import was rejected because files are instance-local, may disagree across nodes, and have no safe authoritative migration rule. Automatic deletion was rejected as destructive and unnecessary for correct runtime behavior.

### 5. Add reset to the existing REST resource and authorization policy

Add `DELETE /api/projects/{projectId}/publication-templates` beside the current `GET` and `PUT`. It invokes the same publication-template edit authorization used by `PUT`, calls the transactional reset service, and returns the existing `ProjectPublicationTemplatesResponse` shape populated with defaults.

This keeps clients on one resource and avoids a special action endpoint. A per-field delete endpoint is rejected because partial reset is not a supported state. The controller continues to own authorization and project visibility behavior, producing the existing `400` (missing, blank, or syntactically invalid value), `403` (no publication-template edit permission), and `404` (missing or inaccessible project) mappings. A database read or write failure surfaces as the existing `5xx` handling; it is not converted into a defaults response, because that would hide an override that is still stored.

### 6. Snapshot effective templates once per run publication attempt

Resolve `ProjectPublicationTemplatesResult` once in `publishRunInternal` after workspace validation and before `createFinalCommits`. Thread that value through `createFinalCommits` → `createFinalCommit` → `writePublishCommitMessage` → `renderPublishCommitMessage`, and through `createOrFindPullRequest` → `renderPublishPrTitle` / `renderPublishPrBody`, for every repository in the attempt. Those three `renderPublish...` methods currently call `resolveEffectiveTemplates` themselves (`RunPublishService` lines 985-1006); after the change they select text from the passed snapshot and perform no lookup. A new call to `publishRunInternal`, including a retry, resolves a new snapshot.

This provides intra-attempt consistency without holding a database transaction across Git and SCM operations. Reading separately at each render point is rejected because a concurrent settings update can mix versions within one publication. Holding locks across the external operations is rejected because it would be long-running and fragile.

`GateApproveCommitService` retains its existing independent effective-template lookup for each approval operation; only its storage source changes.

### 7. Track a server-confirmed frontend baseline and operation generation

Add the delete API and expose `resetTemplates()` plus `hasUnsavedTemplateChanges()` from the settings hook. Store a four-field server-confirmed baseline after load, successful save, and successful reset. Compare current form values with that baseline rather than Ant Design touched state, because programmatic editor updates can mark fields touched.

Maintain a mounted/current-project reference and a monotonically increasing operation generation. Save and reset capture the project ID, generation, submitted/captured values, and operation kind. A response applies only when the component is mounted, the project still matches, and the generation is current. Stale success and error responses produce no field, flag, loading, or notification changes.

On save success, advance the baseline to the values actually submitted but do not replace editors, preserving edits made during the request. On reset success, update the baseline and default flags from the response; replace editors only if their values still equal the captured pre-request values. A newer draft therefore survives while the client still knows the server is now at defaults.

Using one operation guard for save and reset prevents competing requests; navigation or unmount invalidates the active generation and clears local operation state. Alternatives based only on disabling buttons or form touched flags are rejected because they do not protect against navigation, unmount, delayed promises, or programmatic field changes.

### 8. Make reset scope explicit in the UI

Place a secondary restore-all action in the commit-template section header, labelled «Восстановить все шаблоны по умолчанию». Disable it when all default flags are true, during load, or while a template save/reset is pending; symmetrically, disable Save while a reset is pending, so the two operations cannot overlap. The confirmation explicitly names the publication commit message, approval commit message, PR title, and PR body; it adds a draft-loss warning when form values differ from the baseline.

The confirmation body is fixed wording, because a generic «сбросить настройки» does not convey the scope:

> Будут удалены настройки всех четырёх шаблонов проекта: сообщения публикационного коммита, коммита согласования, заголовка PR и описания PR. Вместо них будут использоваться системные шаблоны из поставки приложения.

When `hasUnsavedTemplateChanges()` is true, append:

> Несохранённые изменения в редакторах также будут потеряны.

Only confirmation sends `DELETE`. Success uses the returned values/flags and shows a localized success message; failure preserves the current form and flags and shows a localized error. Russian and English messages must carry equivalent meaning; English keys render the same two sentences and the same button label.

All five texts (button label, confirmation body, unsaved-draft warning, success, error) go through `t('projectSettings.*')` in both `ru.json` and `en.json`, as the rest of this page already does — it holds no hard-coded user-visible strings and the two locale files currently have identical key sets. Adding a literal or a single-locale key would break that invariant, so the page tests assert both locales.

### 9. Verify behavior at each boundary

Add a persistence integration test for row round-trip and physical-delete cascade; service tests for defaults, stored sets, create/update, validation atomicity, reset idempotency, and legacy-file isolation; controller tests for response compatibility, persistence, authorization, and errors; and runtime tests for one snapshot per attempt and a fresh snapshot on retry.

Frontend tests cover button state, explicit confirmation wording, cancellation, success/failure, unsaved drafts, edits made during pending operations, project navigation, unmount/stale responses, and complete save payloads. Product documentation in both languages explains packaged defaults, database-backed full sets, full reset, and the absence of legacy-file migration.

## Affected Files

Expect roughly 25 files. Deviating by one or two is acceptable where existing exports or tests can be reused; a larger spread means the scope drifted.

| Area | Files |
|---|---|
| Database | `backend/src/main/resources/db/changelog/106-project-publication-templates.sql` (new), `backend/src/main/resources/db/changelog/db.changelog-master.yaml` |
| Model and storage | `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectPublicationTemplates.java` (new), `backend/src/main/java/ru/hgd/sdlc/application/project/port/out/ProjectPublicationTemplatesRepository.java` (new), `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectPublicationTemplatesJpaRepository.java` (new), `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectPublicationTemplatesRepositoryImpl.java` (new), `backend/src/main/java/ru/hgd/sdlc/bootstrap/PersistenceAdaptersConfig.java`, `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectPublicationTemplateStore.java` (delete) |
| Behavior and API | `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectPublicationTemplateService.java`, `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`, `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java` |
| Backend tests | `backend/src/test/java/ru/hgd/sdlc/adapters/persistence/project/ProjectPublicationTemplatesJpaRepositoryTest.java` (new), `backend/src/test/java/ru/hgd/sdlc/application/project/ProjectPublicationTemplateServiceTest.java`, `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`, `backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java` |
| Frontend API and state | `frontend/src/domains/project/projects/api/projectsApi.ts`, `frontend/src/domains/project/projects/api/index.ts`, `frontend/src/domains/project/settings/api/projectSettingsApi.ts`, `frontend/src/domains/project/settings/api/index.ts`, `frontend/src/domains/project/settings/hooks/useProjectSettings.ts` |
| Frontend UI and tests | `frontend/src/domains/project/settings/ui/ProjectSettingsPage.tsx`, `frontend/src/domains/project/settings/ui/ProjectSettingsPage.test.tsx` (new), `frontend/src/shared/i18n/locales/ru.json`, `frontend/src/shared/i18n/locales/en.json` |
| Product docs | `docs/product/product-ru/capabilities/projects/project-configuration.md`, `docs/product/product-en/capabilities/projects/project-configuration.md` |

`ProjectPageContextResolver` and `GateApproveCommitService` consume `ProjectPublicationTemplateService` as well; they keep their current call sites and are only re-verified by their existing tests.

## Risks / Trade-offs

- **Existing filesystem overrides stop applying immediately** → Call this out as a compatibility break, document rollout behavior, leave files untouched for manual recovery, and test that no fallback remains.
- **Migration numbering can conflict with concurrent branches** → Recheck the last Liquibase include immediately before implementation and choose the next free number rather than copying the stale plan value.
- **H2 and PostgreSQL may differ on UUID, `TEXT`, timestamps, or cascade behavior** → Follow existing formatted-SQL patterns, run the H2 integration suite, and review the migration against PostgreSQL syntax.
- **Two first-time saves can race on the primary key** → Let the database reject the losing overlapping transaction; never retry by creating partial rows or falling back to files.
- **Reset and save can complete out of order** → Serialize template operations in the UI and use generation guards; each backend transaction remains atomic, with last-completed server operation determining persisted state.
- **Optimistic locking does not prevent stale sequential browser saves** → Accept documented last-write-wins semantics because no client version protocol is introduced.
- **Passing the snapshot through publication methods changes several signatures** → Keep the change mechanical and verify single- and multi-repository publication plus retry behavior with focused tests.
- **Project archive is not physical deletion** → Test the foreign-key cascade using a physical repository/native delete and separately retain current archive behavior.

## Migration Plan

1. Recheck the Liquibase master changelog and add the next numbered table-creation migration before deploying application code that expects the repository.
2. Deploy the backend migration and application changes together. Existing projects initially have no row and therefore resolve packaged defaults.
3. Deploy the frontend reset workflow and matching product documentation. The existing `GET` and `PUT` response shape remains compatible during rollout.
4. Do not migrate or remove legacy files. Operators may retain them for manual comparison or recovery, but the running application no longer consults them.
5. If application rollback is required, roll back application binaries without dropping the new table; older binaries can continue using filesystem overrides and ignore the additive table. Remove the table only through a separately reviewed migration after confirming no retained data is needed.
