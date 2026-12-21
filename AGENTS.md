# Repository Guidelines

## Project Structure & Module Organization

- `backend/` is the Spring Boot and Java 21 Gradle build.
- `backend/modules/` contains domain-owned models, use cases, persistence adapters, and public Java contracts. Orchestration owns Run state and execution rules, Evaluation owns benchmark state and execution rules.
- `backend/shared-kernel/` contains cross-domain technical primitives. `backend/runtime-composition/` contains shared role wiring and cross-domain adapters.
- `backend/database-schema/` contains the production Liquibase changelogs shared by all runtime roles.
- `backend/control-plane/` contains the Control Plane composition, HTTP endpoints, and API entry point. `backend/worker/` supplies physical execution adapters, agent processes, and workspaces.
- `backend/standalone/` combines API and worker in one application, serves the SPA, and hosts cross-module integration and architecture tests. Module tests live under each module's `src/test/`.
- `backend/app-resources/` holds shared application configuration. Schemas, templates, and runtime assets live under the owning module's `src/main/resources/`.
- `frontend/`: React + TypeScript + Vite app (`src/domains/<name>/<feature>/{api,model,ui,hooks}`, `src/shared`, `src/app`).
- `testing/e2e/` contains Playwright tests, API fixtures, page objects, and the isolated local test runner.
- `testing/tools/` contains the demo MCP server, Jenkins emulator, and webhook receiver.
- `deploy/` contains Dockerfiles, Compose and Kubernetes manifests, and deployment scripts.
- `docs/`: technical specs (`docs/spec/README.md`), developer onboarding (`docs/onboarding/developer-onboarding.md`), user guide, and product documentation.
- `openspec/`: capability specs and change proposals; consult relevant specs and existing change artifacts when working on a feature.
- `.gitverse/workflows/`: CI and release workflows; `.gitverse/workflows/ci.yml` defines the build and regression checks.

## Codebase Navigation

- Prefer CodeGraph for symbol discovery, call chains, dependency analysis, and change impact analysis when available. Use the `codegraph_explore` MCP tool or the `codegraph explore` CLI.
- If CodeGraph is installed and the current checkout or worktree has no index, run `codegraph init --local-only --yes` from its root. Reuse the local index and let the MCP server update it as files change.
- Use regular source navigation when CodeGraph is unavailable. Check relevant source and tests when graph results are incomplete or stale.

## Build, Test, and Development Commands

- Prerequisites: Java 21 and Node/npm; set `JAVA_HOME` to Java 21. CI uses Node 22.
- Local PostgreSQL: `docker compose -f deploy/compose.dev.yaml up -d --wait`.
- Local backend: load the standalone environment, then `cd backend && ./gradlew :standalone:bootRun` (`local,postgres`). Setup for the key, persistent workspace, and Linux supervisor is in [Local installation](docs/user-guide/getting-started/local-installation.md).
- Standalone JAR with frontend: `cd backend && ./gradlew :standalone:bootJar`. Separate role JARs: `./gradlew :control-plane:bootJar :worker:bootJar`.
- Backend tests: `cd backend && ./gradlew test`
- Single backend test: `cd backend && ./gradlew :standalone:test --tests "ru.hgd.sdlc.api.ApiSmokeTest"`
- PostgreSQL migration tests (Docker required): `cd backend && ./gradlew :standalone:postgresMigrationTest`.
- Journal Kafka adapters against a real broker (Docker required): `cd backend && ./gradlew auditKafkaTest`.
- Frontend dev server: `cd frontend && npm ci && npm run dev`
- Frontend production build: `cd frontend && npm run build`
- Frontend checks (run from `frontend/`): `npm test`, `npm run typecheck`, `npm run lint`. The Vite build does not run typechecking.
- E2E setup: install frontend dependencies, then `cd testing/e2e && npm ci && npx playwright install chromium`.
- Isolated E2E run (from repository root): `testing/e2e/scripts/run-local.sh`; requires Java 21 and `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`, starts an H2 backend with the `e2e` profile and frontend preview. Pass a test path after `--` to run a focused scenario; see `testing/e2e/README.md`.
- E2E typecheck: `cd testing/e2e && npm run typecheck`

## Coding Style & Naming Conventions

- Follow `.editorconfig`: UTF-8, spaces, trim trailing whitespace, final newline.
- Indentation: 4 spaces for `*.java`/`*.kt`, 2 spaces elsewhere (JS/JSX/Markdown/YAML).
- Java: `PascalCase` classes, `camelCase` methods/fields, package root `ru.hgd.sdlc`.
- React (TypeScript): component files in `PascalCase` (for example `FlowEditor.tsx`), hooks in `useX` form (for example `useRunPolling.ts`).
- Keep controllers thin; place business rules in application/domain services.
- Preserve backend dependency boundaries enforced by `ArchitectureTest` and `RuntimeArchitectureTest`.
- Follow `frontend/eslint.config.js`: use public domain/feature exports for cross-domain imports; UI accesses the network through hooks, and model code stays independent of the API layer.
- Keep UI translations in `frontend/src/shared/i18n/locales/{ru,en}.json` in sync; locale key parity is tested.

## Testing Guidelines

- Backend uses JUnit 5, Spring Boot Test, Mockito, and ArchUnit. Most database integration tests use H2; PostgreSQL tests also use Testcontainers.
- PostgreSQL tests marked `disabledWithoutDocker = true` skip when Docker is unavailable. `ExternalAdapterProjectMigrationPostgresTest`, `AiClarificationMigrationPostgresTest`, `RunExecutionColumnCleanupPostgresTest`, and `ClusterConfigurationMigrationPostgresTest` run separately via `:standalone:postgresMigrationTest`.
- Name tests `*Test.java`; use descriptive method names (`scenarioExpectedOutcome`).
- Prefer unit tests for services and focused integration tests for REST/controllers.
- Run full backend suite before PR: `cd backend && ./gradlew test`.
- Frontend unit/component tests use Vitest and Testing Library; run tests, typecheck, and lint for frontend changes.
- For browser regression coverage, use the existing Playwright fixtures/page objects and stable `data-testid` locators. Prepare scenario data through the API; see `testing/e2e/README.md`.
- When asked to run E2E, use `testing/e2e/scripts/run-local.sh` (pass a test path after `--` for a focused run). It starts a disposable `e2e` backend with H2 and an isolated workspace. Do not point Playwright at the working platform or use `--skip-backend` for a regression run.
- If an E2E test fails, inspect the failing step, API response, `testing/e2e/.run/inst-*/backend.log`, test data, and relevant code/specs. Classify the cause as a product regression, intended contract change requiring a test update, test/fixture defect, environment or credential failure, or timing issue. Rerun the focused test only when it resolves a concrete uncertainty; a passing rerun does not erase the original failure. Do not weaken assertions just to make the suite pass.
- Report the E2E command, number of passing/failing tests, each failure's expected and actual behavior, evidence, cause classification, and any fix plus verification. If the cause remains uncertain, say so. Keep tokens and secrets out of logs and reports.

## Commit & Pull Request Guidelines

- Use Conventional Commits: `type(scope): short summary`.
- Allowed `type` values: `feat`, `fix`, `docs`, `refactor`, `test`, `chore`, `ci`, `ui`.
- `scope` is optional and names a component or domain, for example `flow`, `authz`, `run-code-editor`, `sync`.
- Write the summary in imperative mood, lowercase unless a proper name requires otherwise, and without a trailing period.
- Examples: `feat(authz): add team-scoped access`, `fix(run-code-editor): preserve draft`, `docs: update contributing guide`.
- Keep commits atomic and imperative; avoid mixing refactor and feature work in one commit.
- PRs should include: problem statement, key changes, test evidence (command output summary), and linked issue/task.
- Do not create screenshots or screen recordings, or save visual evidence, unless the user explicitly requests it. Report UI verification in text.

## Security & Configuration Tips

- Use env vars for DB config (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`); do not commit secrets.
- Backend startup requires `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`: generate a Base64-encoded 32-byte key once with `openssl rand -base64 32`, store it securely, and reuse it for the same database. Changing or losing it makes saved external-adapter tokens unreadable. See `docs/user-guide/getting-started/local-installation.md`.
- Default local auth seed is for development only (`admin/admin`); never reuse in shared environments.
- Production creates the first administrator through the bootstrap procedure, not the local seed; see `docs/user-guide/getting-started/docker-installation.md`.
- The user activity journal is governed by configuration, not by the UI: mandatory categories, minimum retention, archive and local buffer directories, and the storage quota come from `AUDIT_USER_ACTIVITY_*` variables (see `docs/user-guide/getting-started/docker-installation.md`). New capture points go through `UserActivityRecorder` and keep identifiers and facts in `details`, never secrets or content; values pass through `ActivityDetailsSanitizer`.
