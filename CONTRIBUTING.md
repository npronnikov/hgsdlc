# Contributing to Human Guided SDLC

Thank you for your interest in Human Guided SDLC. Contributions of all sizes are
welcome, including bug fixes, documentation improvements, tests, and new
features.

[Русская версия](CONTRIBUTING.ru-RU.md)

## Code of Conduct

Be respectful, constructive, and professional in all project interactions.
Harassment, discrimination, personal attacks, and disruptive behavior are not
acceptable. Maintainers may edit or remove inappropriate content and restrict
participation when necessary.

Report conduct concerns privately to `hgsdlc@sberbank.ru`.

## Ways to Contribute

You can help by:

- reporting reproducible bugs;
- proposing improvements or new features;
- fixing defects or improving performance;
- adding or improving tests;
- improving documentation and examples;
- reviewing open pull requests.

## Security Issues

Do not report suspected vulnerabilities in a public GitVerse task or change
request. Send a private report to `hgsdlc@sberbank.ru` with:

- the affected version or commit;
- a description of the impact;
- reproduction steps or a proof of concept;
- any known workaround.

Do not include real credentials, personal data, or other secrets. The
maintainers will respond as availability permits and will coordinate disclosure
after assessing the report.

## Before You Start

Small bug fixes and documentation corrections may be submitted directly as a
pull request.

Before implementing a new feature, a large change, or a decision that may be
controversial, create a task in the
[GitVerse repository](https://gitverse.ru/kakvsbere/hgsdlc) and discuss the
problem, intended behavior, scope, risks, and alternatives. This avoids
duplicate work and makes it possible to agree on the direction before a large
implementation is written.

Keep every contribution focused on one logical change. If you discover an
unrelated problem, create a separate task or pull request instead of fixing it
incidentally.

## Prerequisites

For the standard development setup you need:

- Git;
- Java 21;
- Node.js 22 and npm;
- Docker and Docker Compose only when testing with PostgreSQL.

## Local Development

The simplest development setup runs the backend with its in-memory H2 database
and the frontend in a separate terminal.

Start the backend:

```bash
cd backend
./gradlew bootRun
```

Start the frontend in another terminal:

```bash
cd frontend
npm ci
npm run dev
```

Then open:

- frontend: `http://localhost:5173`;
- backend API: `http://localhost:8080`;
- health check: `http://localhost:8080/actuator/health`.

The development-only seeded credentials are `admin` / `admin`. Never reuse
them in a shared or production environment.

H2 data is not retained between backend restarts. PostgreSQL setup and other
installation options are described in
[`docs/onboarding/installation.md`](docs/onboarding/installation.md).

## Project Structure

- `backend/` — Spring Boot API, domain and application services, runtime,
  persistence adapters, and Liquibase migrations;
- `frontend/` — React, TypeScript, and Vite application;
- `e2e/` — Playwright end-to-end tests;
- `deploy/` — Dockerfiles, Compose files, and deployment scripts;
- `docs/` — architecture, specifications, onboarding, and release notes.

Keep controllers thin and place business rules in application or domain
services. In the frontend, follow the existing domain structure under
`src/domains/<domain>/<feature>/{api,model,ui,hooks}` and reuse shared code from
`src/shared` where appropriate.

Follow `.editorconfig`: UTF-8, spaces, trimmed trailing whitespace, and a final
newline. Java and Kotlin use four-space indentation; JavaScript, TypeScript,
Markdown, and YAML use two spaces.

## GitVerse Workflow

We follow [GitHub Flow](https://docs.github.com/en/get-started/using-github/github-flow)
for contributions: one logical change, one short-lived branch, a pull request,
checks and review, then merge and branch cleanup. We use this workflow on
GitVerse for code, tests, and documentation alike.

In this project, `master` is the only main branch and the target for contributions.
The team keeps `release/*` for its internal release process;
contributors do not need to create release branches or promote changes between
them. Merging a contribution into `master` does not publish a release.

![GitHub Flow: branch from master, commit and push, open a pull request, pass checks and review, squash merge into master, then delete the feature branch.](docs/images/contributing/github-flow-branches.en.png)

*One change moves from a short-lived branch back into `master` after review.*

All changes are submitted through a GitVerse pull request. Direct pushes to
`master` and `release/*` are not allowed.

1. Fork the [canonical repository](https://gitverse.ru/kakvsbere/hgsdlc) on
   GitVerse.
2. Clone your fork and add the canonical repository as `upstream`:

   ```bash
   git clone https://gitverse.ru/<your-username>/hgsdlc.git
   cd hgsdlc
   git remote add upstream https://gitverse.ru/kakvsbere/hgsdlc.git
   git fetch upstream
   ```

3. Create a short-lived branch from the latest `master`:

   ```bash
   git switch -c feature/short-description upstream/master
   ```

4. Commit, test, and push the branch to your fork:

   ```bash
   git push -u origin feature/short-description
   ```

5. Open a GitVerse pull request from your fork into the canonical
   repository's `master` branch. Check the target manually: ordinary
   contributions must target `master`, not `release/*`.
6. Address review comments in the same branch and push additional commits to
   update the request. Resolve conflicts and rerun the relevant checks after
   changes. You can open the request early for feedback and mark it as not yet
   ready for merge.
7. Once the required checks pass and a human maintainer approves, a maintainer
   merges the request, normally using squash merge. The author must not approve
   or merge their own request.
8. Delete the short-lived branch after merge. Fetch `upstream` again and start
   the next change from the updated `upstream/master`.

![Pull request review: checks and review lead to approval and merge; feedback or failed checks loop through branch updates and rechecks; delete the branch after merge.](docs/images/contributing/github-flow-review.en.png)

*Feedback and failed checks return the change to the same branch for another
review cycle. Merge requires passing checks and maintainer approval.*

Use these branch prefixes:

- `feature/` — new functionality;
- `fix/` — bug fixes;
- `refactor/` — behavior-preserving refactoring;
- `docs/` — documentation only;
- `test/` — tests only;
- `chore/` — tooling, dependencies, or repository maintenance.

The team's internal release and hotfix process is maintained separately in
[`docs/maintainers/release-process.md`](docs/maintainers/release-process.md).

## Commits and Pull Request Titles

Use [Conventional Commits](https://www.conventionalcommits.org/):

```text
<type>(<optional-scope>): <short imperative summary>
```

Allowed types are `feat`, `fix`, `docs`, `refactor`, `test`, `chore`, `ci`, and
`ui`.

Examples:

```text
feat(flow): add version comparison
fix(authz): reject access outside the user's team
docs: clarify PostgreSQL setup
```

Use the same format for the pull request title. Commit messages, pull requests,
and review discussions may be written in English or Russian, but they
must be clear enough for the reviewers involved.

The default merge strategy is squash merge, producing one clean Conventional
Commit per pull request. Maintainers may preserve individual commits for
branches maintained by the permanent project team when that history is useful.

## Tests and Quality Checks

Run the checks relevant to the code you changed before requesting review.

Backend:

```bash
cd backend
./gradlew test
./gradlew build
```

Frontend:

```bash
cd frontend
npm ci
npm run typecheck
npm run lint
npm test
npm run build
```

For changes to critical user journeys, also run the Playwright suite:

```bash
cd e2e
npm ci
npx playwright install --with-deps chromium
./scripts/run-local.sh
```

For other changes, local end-to-end testing is optional. Repository automation
may run a broader test set when it is available.

Add or update tests for behavior changes. Documentation-only changes do not
normally require new tests, but all commands and examples must be verified.

### Database Migrations

If a change modifies the database schema:

- add a new Liquibase migration under
  `backend/core/src/main/resources/db/changelog/`;
- choose a filename number that is unused in the target branch;
- register it in `db.changelog-master.yaml`;
- do not rewrite a migration that may already have been applied;
- describe compatibility and rollback considerations in the pull request.

## AI-Assisted Contributions

AI-assisted contributions are welcome under these conditions:

1. Disclose AI use in the initial task or pull request and name the tools and
   models used.
2. Review all generated code, tests, documentation, and configuration before
   requesting review.
3. Understand the submitted change and be able to explain every material
   decision to a reviewer.
4. Test the result and remove generated mistakes, duplication, irrelevant
   changes, and misleading comments.
5. Do not send credentials, personal data, confidential project information,
   or other secrets to an AI service.
6. Make sure generated content does not introduce incompatible licenses or
   copy material that you do not have the right to contribute.

The contributor remains responsible for the entire submission regardless of
which tools were used.

## Documentation and Translations

Documentation improvements follow the same fork and review workflow as code.
Documentation-only branches should use the `docs/` prefix.

`CONTRIBUTING.md` is the canonical English version of this guide.
`CONTRIBUTING.ru-RU.md` is its Russian translation. Any change to one version
must update the other in the same pull request.

## Submitting a Pull Request

Before requesting review, make sure that:

- the request contains one logical change;
- the description explains what changed and why;
- a related GitVerse task is linked when one is required;
- relevant tests and quality checks pass locally;
- behavior changes have appropriate test coverage;
- user-facing documentation is updated;
- database migrations are included and documented when needed;
- AI assistance is disclosed when used;
- no credentials, personal data, generated artifacts, or unrelated changes are
  included.

Screenshots or a short recording are not required for every UI change, but the
author must provide them when a reviewer requests visual evidence.

## Review Process

A maintainer will review the request as availability permits. Review comments
and requested changes are a normal part of collaboration. If you disagree with
feedback, explain the technical reasoning and alternatives rather than silently
ignoring the comment.

Maintainers run the project's coding-agent review; external contributors do not
need access to a specific AI review tool. A human maintainer evaluates that
report, performs the final review, and decides whether the request can be
merged. Approval may be reset when new commits materially change the request.

## License

The project is licensed under the Apache License 2.0. By submitting a
contribution, you agree that your contribution may be distributed under the
same license and confirm that you have the right to submit it. The project does
not currently require a separate Contributor License Agreement or Developer
Certificate of Origin sign-off.
