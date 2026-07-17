# Source Control SCM Contract Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the Source Control SCM integration follow the supplied Swagger create, response, and status contracts.

**Architecture:** Keep the existing Map-based JSON parsing and provider client boundary. Parse only the minimum PRInfo fields, use the response `Location` header as a fallback, and canonicalize provider aliases at the router boundary.

**Tech Stack:** Java 21, Spring Boot, JDK HttpClient, Jackson, JUnit 5.

## Global Constraints

- Do not introduce dedicated Source Control DTOs.
- Do not refactor string literals into constants.
- Send only `title`, `head`, `base`, and optional `body` when creating a PR.
- Enforce maximum lengths of 100 for `title`, `head`, and `base`, and 512 for `body`.

---

### Task 1: Lock down the Source Control response contract

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/publication/ScmApiClientTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/SourceControlScmApiClient.java`

**Interfaces:**
- Consumes: `SourceControlScmApiClient.createOrFindPullRequest(...)` and `fetchPrState(...)`.
- Produces: Map-based parsing of `index`, `html_url`, `url`, `state`, and `merge_commit_sha`.

- [ ] Add tests proving that `PRInfo.index` and `html_url` are returned from a 201 response.
- [ ] Add a test proving that relative `Location` supplies the index and URL when body fields are absent.
- [ ] Add a test proving that GET state `merged` produces merged/closed state and reads `merge_commit_sha`.
- [ ] Run `./gradlew test --tests "ru.hgd.sdlc.application.publication.ScmApiClientTest"` and confirm the new assertions fail.
- [ ] Change response parsing to use only the supplied PRInfo fields and `Location` fallback.
- [ ] Run the focused test and confirm it passes.

### Task 2: Enforce Swagger request limits

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/publication/ScmApiClientTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/SourceControlScmApiClient.java`

**Interfaces:**
- Consumes: create request arguments.
- Produces: `ValidationException` before HTTP for values over documented limits.

- [ ] Add parameter-limit tests for `title`, `head`, `base`, and `body`.
- [ ] Run the focused tests and confirm failure because no validation exists.
- [ ] Add minimal length validation before creating the request.
- [ ] Run the focused tests and confirm they pass.

### Task 3: Canonicalize provider aliases at routing boundaries

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/publication/ScmApiClientRoutingTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/ScmApiClientRouter.java`

**Interfaces:**
- Consumes: provider values accepted by `createOrFindPullRequest(...)` and `fetchPrState(...)`.
- Produces: identical routing for `source control`, `source_control`, and `source-control`.

- [ ] Add an end-to-end router test using the spaced provider name.
- [ ] Run the routing test and confirm it fails with `Unsupported scm_provider`.
- [ ] Reuse canonical provider normalization in `clientFor(...)` without adding provider-specific router branches.
- [ ] Run the routing test and confirm it passes.

### Task 4: Complete tenant and base URL regression coverage

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/publication/ScmApiClientTest.java`

**Interfaces:**
- Consumes: `resolveTenantId(String)` and configured API base URLs.
- Produces: coverage for all five tenant hosts, `api.` prefix, unknown-host fallback, and `/sc/api/v3` normalization.

- [ ] Add assertions for every documented host and UUID.
- [ ] Add a request test with an API URL ending in `/sc/api/v3` and verify no duplicate API path.
- [ ] Run the focused SCM tests and confirm they pass with the existing tenant/base URL implementation.

### Task 5: Verify the complete change

**Files:**
- Verify all modified backend files and this plan/spec only.

- [ ] Run `git diff --check`.
- [ ] Run `./gradlew test` from `backend`.
- [ ] Compare the final diff against the supplied Swagger contract and confirm the string-hardcode refactor was not performed.
