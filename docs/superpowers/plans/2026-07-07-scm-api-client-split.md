# SCM API Client Split Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Split the SCM API client into an interface plus provider-specific Spring beans for GitHub, Gitea, and Bitbucket Server while keeping existing publication behavior unchanged.

**Architecture:** Keep shared SCM contract types in one interface, move provider HTTP behavior into separate `@Component` implementations, and add a small router bean that selects the right client by normalized provider. Existing services keep the same high-level flow and only depend on the abstraction.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Mockito, `java.net.http.HttpClient`

## Global Constraints

- Keep supported SCM providers limited to `github`, `gitea`, and `bitbucket`.
- Preserve current PR create / lookup / poll behavior for all supported providers.
- Do not change publish flow semantics outside the SCM client split.
- Keep validation messages stable where possible.

---

### Task 1: Define the interface contract

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/publication/ScmApiClient.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPipeline.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/publication/ScmApiClientRoutingTest.java`

**Interfaces:**
- Consumes: `List<ScmApiClient>` via Spring injection in the router.
- Produces: `ScmApiClient` interface, `PrResult`, `PrState`, and `PrCoordinates` contract types.

- [ ] **Step 1: Write the failing test**

```java
@Test
void springChoosesProviderSpecificClientByProviderName() {
    // assert router returns github/gitea/bitbucket beans
}
```

- [ ] **Step 2: Run the test and confirm it fails**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.publication.ScmApiClientRoutingTest"`

- [ ] **Step 3: Write the minimal interface and router**

```java
public interface ScmApiClient {
    String provider();
    boolean supports(String provider);
    // existing PR methods and nested DTOs
}
```

- [ ] **Step 4: Run the test and confirm it passes**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.publication.ScmApiClientRoutingTest"`

### Task 2: Move provider implementations out of the monolith

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/publication/GithubScmApiClient.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/publication/GiteaScmApiClient.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/publication/BitbucketScmApiClient.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/ScmApiClientRouter.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/publication/ScmApiClientTest.java`

**Interfaces:**
- Consumes: shared DTOs and common URL helpers.
- Produces: provider-specific HTTP behavior and parsing.

- [ ] Write failing provider tests first
- [ ] Implement the minimal provider classes
- [ ] Verify PR create / conflict lookup / polling tests pass

### Task 3: Update consumers and DI wiring

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPipeline.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/publication/PublicationServiceTest.java`

**Interfaces:**
- Consumes: router bean and interface DTOs.
- Produces: unchanged behavior from the caller perspective.

- [ ] Update constructor injections to the router or interface
- [ ] Adjust tests to mock the abstraction instead of the old concrete class
- [ ] Run the backend test suite

