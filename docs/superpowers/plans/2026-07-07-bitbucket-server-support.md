# Bitbucket Server Support Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add Bitbucket Server/Data Center as a supported SCM provider for catalog PR publishing and PR polling while keeping GitHub and Gitea behavior unchanged.

**Architecture:** Keep the provider decision in the existing settings and publication flow, but extend the provider allowlist and SCM client with a Bitbucket Server branch. Reuse the current `scm_api_token` and `git_username` fields for Bitbucket HTTP Basic auth, and use Bitbucket Server REST endpoints for PR create, lookup, and status polling.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Mockito, React + Vite, Bitbucket Server REST API 1.0.

## Global Constraints

- Preserve existing GitHub and Gitea behavior.
- Do not add new credential fields unless Bitbucket support proves impossible with the existing ones.
- Keep the UI select list and backend validation in sync.
- Use TDD: write the failing test first, verify it fails, then implement the minimal code.

---

### Task 1: Backend provider allowlist and Bitbucket PR client

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPipeline.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/ScmApiClient.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/publication/ScmApiClientTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java`

**Interfaces:**
- Consumes: existing `SettingsService.RuntimeSettings`, `PublicationPipeline`, and Bitbucket Server REST endpoints.
- Produces: Bitbucket Server support for `scm_provider=bitbucket`, PR creation/lookup/polling, and updated provider validation.

- [ ] **Step 1: Write the failing tests**

```java
@Test
void normalizeScmProviderAcceptsBitbucket() {
    SettingsNormalizer normalizer = new SettingsNormalizer();
    assertEquals("bitbucket", normalizer.normalizeScmProvider("bitbucket"));
}

@Test
void createOrFindPullRequestUsesBitbucketServerEndpoints() {
    ScmApiClient client = new ScmApiClient();
    assertDoesNotThrow(() -> client.createOrFindPullRequest(
            "https://bitbucket.example.com/scm/PRJ/catalog.git",
            "main",
            "bitbucket",
            "https://bitbucket.example.com",
            "token",
            "feature/branch",
            "Title",
            "Body"
    ));
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.publication.ScmApiClientTest" --tests "ru.hgd.sdlc.application.settings.SettingsServiceTest"`

Expected: fail because Bitbucket is not yet accepted and the client has no Bitbucket branch.

- [ ] **Step 3: Write minimal implementation**

Implement `bitbucket` as an accepted provider in settings validation and catalog update flows. Add Bitbucket Server handling in `ScmApiClient` for:
- PR creation via `POST /rest/api/1.0/projects/{projectKey}/repos/{repositorySlug}/pull-requests`
- PR lookup via `GET` on the same resource
- PR status parsing from the response JSON

Use HTTP Basic auth with `git_username` and `scm_api_token`.

- [ ] **Step 4: Run the tests to verify they pass**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.publication.ScmApiClientTest" --tests "ru.hgd.sdlc.application.settings.SettingsServiceTest"`

Expected: pass.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPipeline.java backend/src/main/java/ru/hgd/sdlc/application/publication/ScmApiClient.java backend/src/test/java/ru/hgd/sdlc/application/publication/ScmApiClientTest.java backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java
git commit -m "feat: add bitbucket server scm support"
```

### Task 2: Frontend settings and UI verification

**Files:**
- Modify: `frontend/src/pages/Settings.jsx`
- Modify: `frontend/src/pages/Settings.readonly.test.jsx`

**Interfaces:**
- Consumes: runtime settings API response with `scm_provider=bitbucket`.
- Produces: Settings UI that can display and save Bitbucket Server as an SCM provider.

- [ ] **Step 1: Write the failing test**

```jsx
test('shows bitbucket in scm provider options', async () => {
  // render settings form and assert Bitbucket is present in the select options
});
```

- [ ] **Step 2: Run the test to verify it fails**

Run:
`cd frontend && npm test -- --runInBand`

Expected: fail because Bitbucket is not in the select options yet.

- [ ] **Step 3: Write minimal implementation**

Add `Bitbucket Server` to the SCM provider select options and update helper text to mention the Bitbucket Server API base URL format.

- [ ] **Step 4: Run the test to verify it passes**

Run:
`cd frontend && npm test -- --runInBand`

Expected: pass.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/pages/Settings.jsx frontend/src/pages/Settings.readonly.test.jsx
git commit -m "feat: expose bitbucket server in settings ui"
```
