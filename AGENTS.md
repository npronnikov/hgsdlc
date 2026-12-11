# Repository Guidelines

## Project Structure & Module Organization

- `backend/`: Spring Boot (Java 21) API, domain/application/runtime layers, Liquibase, and persistence adapters.
- `backend/src/main/resources/`: app config, DB changelogs, JSON schemas, runtime assets, templates.
- `backend/src/test/java/`: JUnit 5 tests (unit, integration, architecture).
- `frontend/`: React + TypeScript + Vite app (`src/domains/<name>/<feature>/{api,model,ui,hooks}`, `src/shared`, `src/app`).
- `e2e/`: Playwright tests, API fixtures, page objects, and isolated local test-stand scripts.
- `cli/`: npm CLI (`cli/npm/hgsdlc-cli`), distribution server, and CLI tests.
- `tools/`: MCP server, Jenkins emulator, and webhook receiver for development/testing.
- `deploy/`: Dockerfiles, compose files, deploy/rollback scripts.
- `docs/`: technical specs (`docs/spec/README.md`), developer onboarding (`docs/onboarding/developer-onboarding.md`), user guide, and product documentation.
- `openspec/`: capability specs and change proposals; consult relevant specs and existing change artifacts when working on a feature.
- `.gitverse/workflows/`: CI and release workflows; `.gitverse/workflows/ci.yml` defines the build and regression checks.

## Build, Test, and Development Commands

- Prerequisites: Java 21 and Node/npm; set `JAVA_HOME` to Java 21. CI uses Node 22.
- Local Postgres stack: `docker compose -f deploy/compose.dev.yaml up -d`
- Backend run (`local` profile by default, H2 unless DB settings are supplied): `cd backend && ./gradlew bootRun`; export `HGSDLC_SECRET_STORE_ENCRYPTION_KEY` first (see below). For local PostgreSQL configuration, see `docs/user-guide/getting-started/local-installation.md`.
- Backend build: `cd backend && ./gradlew build`. `bootJar` builds and embeds the frontend by default; use `./gradlew build -PskipFrontend=true` for a backend-only build.
- Backend tests: `cd backend && ./gradlew test`
- Single backend test: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.api.ApiSmokeTest"`
- PostgreSQL migration tests (Docker required): `cd backend && ./gradlew postgresMigrationTest`
- Journal Kafka adapters against a real broker (Docker required): `cd backend && ./gradlew auditKafkaTest`
- Frontend dev server: `cd frontend && npm ci && npm run dev`
- Frontend production build: `cd frontend && npm run build`
- Frontend checks (run from `frontend/`): `npm test`, `npm run typecheck`, `npm run lint`. The Vite build does not run typechecking.
- E2E setup: install frontend dependencies, then `cd e2e && npm ci && npx playwright install chromium`.
- Isolated E2E run (from repository root): `e2e/scripts/run-local.sh`; requires Java 21 and `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`, starts an H2 backend with the `e2e` profile and frontend preview. Pass a test path after `--` to run a focused scenario; see `e2e/README.md`.
- E2E typecheck: `cd e2e && npm run typecheck`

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
- PostgreSQL tests in the standard `test` task are skipped when Docker is unavailable (`disabledWithoutDocker = true`). `ExternalAdapterProjectMigrationPostgresTest` is excluded from that task and runs separately via `postgresMigrationTest`.
- Name tests `*Test.java`; use descriptive method names (`scenarioExpectedOutcome`).
- Prefer unit tests for services and focused integration tests for REST/controllers.
- Run full backend suite before PR: `cd backend && ./gradlew test`.
- Frontend unit/component tests use Vitest and Testing Library; run tests, typecheck, and lint for frontend changes.
- For browser regression coverage, use the existing Playwright fixtures/page objects and stable `data-testid` locators. Prepare scenario data through the API; see `e2e/README.md`.
- When asked to run E2E, use `e2e/scripts/run-local.sh` (pass a test path after `--` for a focused run). It starts a disposable `e2e` backend with H2 and an isolated workspace. Do not point Playwright at the working platform or use `--skip-backend` for a regression run.
- If an E2E test fails, inspect the failing step, API response, `e2e/.run/inst-*/backend.log`, test data, and relevant code/specs. Classify the cause as a product regression, intended contract change requiring a test update, test/fixture defect, environment or credential failure, or timing issue. Rerun the focused test only when it resolves a concrete uncertainty; a passing rerun does not erase the original failure. Do not weaken assertions just to make the suite pass.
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
