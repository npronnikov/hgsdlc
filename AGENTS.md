# Repository Guidelines

## Project Structure & Module Organization
- `backend/`: Spring Boot (Java 21) API, domain/application/runtime layers, Liquibase, and persistence adapters.
- `backend/src/main/resources/`: app config, DB changelogs, JSON schemas, runtime assets, templates.
- `backend/src/test/java/`: JUnit 5 tests (unit, integration, architecture).
- `frontend/`: React + TypeScript + Vite app (доменная архитектура `src/domains/<name>/<feature>/{api,model,ui,hooks}`, `src/shared`, `src/app`).
- `deploy/`: Dockerfiles, compose files, deploy/rollback scripts.
- `docs/`: architecture notes, plans, onboarding, and test strategy.

## Build, Test, and Development Commands
- Backend run (local profile by default): `cd backend && ./gradlew bootRun`
- Backend build: `cd backend && ./gradlew build`
- Backend tests: `cd backend && ./gradlew test`
- Single backend test: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.api.ApiSmokeTest"`
- Frontend dev server: `cd frontend && npm install && npm run dev`
- Frontend production build: `cd frontend && npm run build`
- Local Postgres stack: `docker compose -f deploy/compose.dev.yaml up -d`

## Coding Style & Naming Conventions
- Follow `.editorconfig`: UTF-8, spaces, trim trailing whitespace, final newline.
- Indentation: 4 spaces for `*.java`/`*.kt`, 2 spaces elsewhere (JS/JSX/Markdown/YAML).
- Java: `PascalCase` classes, `camelCase` methods/fields, package root `ru.hgd.sdlc`.
- React (TypeScript): component files in `PascalCase` (for example `FlowEditor.tsx`), hooks in `useX` form (for example `useRunPolling.ts`).
- Keep controllers thin; place business rules in application/domain services.

## Testing Guidelines
- Backend uses JUnit 5, Spring Boot Test, Mockito, and ArchUnit; embedded H2 only — the Testcontainers dependency is present in `build.gradle.kts` but unused in test sources.
- Name tests `*Test.java`; use descriptive method names (`scenarioExpectedOutcome`).
- Prefer unit tests for services and focused integration tests for REST/controllers.
- Run full backend suite before PR: `cd backend && ./gradlew test`.
- Frontend tests: `cd frontend && npm test` (vitest); typecheck: `cd frontend && npm run typecheck`.

## Commit & Pull Request Guidelines
- Use Conventional Commits: `type(scope): short summary`.
- Allowed `type` values: `feat`, `fix`, `docs`, `refactor`, `test`, `chore`, `ci`, `ui`.
- `scope` is optional and names a component or domain, for example `flow`, `authz`, `run-code-editor`, `sync`.
- Write the summary in imperative mood, lowercase unless a proper name requires otherwise, and without a trailing period.
- Examples: `feat(authz): add team-scoped access`, `fix(run-code-editor): preserve draft`, `docs: update contributing guide`.
- Keep commits atomic and imperative; avoid mixing refactor and feature work in one commit.
- PRs should include: problem statement, key changes, test evidence (command output summary), and linked issue/task.
- For UI changes, attach screenshots or short recordings from `frontend`.

## Security & Configuration Tips
- Use env vars for DB config (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`); do not commit secrets.
- Default local auth seed is for development only (`admin/admin`); never reuse in shared environments.
