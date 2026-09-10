# Coding Agent Model Catalog Cache Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (- [ ]) syntax for tracking.

**Goal:** Cache each coding agent's successful non-empty model catalog in backend memory for 24 hours and invalidate stale entries without retrying an already-started AI node.

**Architecture:** AcpCodingAgentModelCatalogAdapter owns a process-local TTL cache keyed by normalized coding-agent ID and preserves its existing single-flight probe behavior. RunModelResolutionService exposes invalidation, performs one safe refresh during pre-execution resolution, and reacts to catalog-affecting settings events; AiNodeExecutionService invalidates on runtime RUN_MODEL_UNAVAILABLE while preserving the existing node failure.

**Tech Stack:** Java 21, Spring Boot events and TransactionalEventListener, JUnit 5, Mockito, Gradle.

---

## File map

- Modify backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java: add per-agent and all-entry invalidation operations with no-op defaults.
- Modify backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java: add TTL storage, monotonic test clock, and invalidation-generation protection.
- Modify backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java: cover TTL, agent isolation, non-cacheable results, invalidation, and probe races.
- Modify backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java: expose invalidation and refresh a missing requested model once.
- Modify backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java: cover safe refresh and persistent rejection.
- Modify backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java: invalidate after ACP rejects a run model.
- Modify backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java: verify invalidation and no automatic second ACP turn.
- Modify backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsUpdatedEvent.java: carry whether catalog inputs changed.
- Modify backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java: compare catalog fingerprints before and after an update.
- Modify backend/src/test/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssemblerTest.java: cover every fingerprint input and exclusion of default_coding_model.

No frontend or API response files change.

### Task 1: Cache successful catalogs for 24 hours

**Files:**
- Modify: backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java:29-105
- Test: backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java

- [ ] **Step 1: Write the failing cache-hit test**

Add a test that calls the current adapter twice and proves key normalization and one ACP process start:

~~~java
@Test
void reusesNonEmptyCatalogWithinTtl() {
    AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
            .thenReturn(sessionWithModel("model-a"));
    AcpProcessLauncher launcher = launcherReturning(connection);
    AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
            launcher, Mockito.mock(AcpProcessManager.class), tempDir);

    List<AcpModelInfo> first = adapter.loadModels(" codex ");
    List<AcpModelInfo> second = adapter.loadModels("codex");

    Assertions.assertEquals(first, second);
    Assertions.assertThrows(UnsupportedOperationException.class,
            () -> second.add(new AcpModelInfo("x", "x", null)));
    Mockito.verify(launcher, Mockito.times(1)).start(
            Mockito.eq(" codex "), Mockito.any(), Mockito.any(UUID.class),
            Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class));
}

private AcpClientSideConnection.SessionResult sessionWithModel(String modelId) {
    return new AcpClientSideConnection.SessionResult(
            "session-" + modelId,
            new AcpClientSideConnection.SessionModelState(
                    List.of(new AcpClientSideConnection.ModelInfo(modelId, modelId, null)),
                    modelId));
}
~~~

- [ ] **Step 2: Run the cache-hit test and verify RED**

Run:

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest.reusesNonEmptyCatalogWithinTtl"
~~~

Expected: FAIL because launcher.start is invoked twice.

- [ ] **Step 3: Implement the minimal immutable TTL cache**

Add HashMap and LongSupplier imports, then add:

~~~java
private static final Duration MODEL_CACHE_TTL = Duration.ofDays(1);

private final long modelCacheTtlNanos;
private final LongSupplier ticker;
private final Object cacheLock = new Object();
private final Map<String, CachedCatalog> cachedCatalogs = new HashMap<>();
private final Map<String, Long> invalidationGenerations = new HashMap<>();

private record CachedCatalog(List<AcpModelInfo> models, long expiresAtNanos) {
    private CachedCatalog {
        models = List.copyOf(models);
    }
}
~~~

Keep existing constructors source-compatible. Delegate the five-argument constructor to this test seam:

~~~java
AcpCodingAgentModelCatalogAdapter(
        AcpProcessLauncher launcher,
        AcpProcessManager processManager,
        Path temporaryRoot,
        Duration probeTimeout,
        RunWorkspaceBootstrap workspaceBootstrap
) {
    this(launcher, processManager, temporaryRoot, probeTimeout, workspaceBootstrap,
            MODEL_CACHE_TTL, System::nanoTime);
}

AcpCodingAgentModelCatalogAdapter(
        AcpProcessLauncher launcher,
        AcpProcessManager processManager,
        Path temporaryRoot,
        Duration probeTimeout,
        RunWorkspaceBootstrap workspaceBootstrap,
        Duration modelCacheTtl,
        LongSupplier ticker
) {
    this.launcher = launcher;
    this.processManager = processManager;
    this.temporaryRoot = temporaryRoot;
    this.probeTimeout = probeTimeout;
    this.workspaceBootstrap = workspaceBootstrap;
    this.modelCacheTtlNanos = modelCacheTtl.toNanos();
    this.ticker = ticker;
}
~~~

Replace loadModels and add helpers:

~~~java
@Override
public List<AcpModelInfo> loadModels(String codingAgent) {
    String key = TextUtil.normalize(codingAgent);
    List<AcpModelInfo> cached = cachedModels(key);
    if (cached != null) {
        return cached;
    }
    CompletableFuture<List<AcpModelInfo>> ownedProbe = new CompletableFuture<>();
    CompletableFuture<List<AcpModelInfo>> existingProbe = inFlightProbes.putIfAbsent(key, ownedProbe);
    if (existingProbe != null) {
        return awaitProbe(existingProbe);
    }

    long generation = generationOf(key);
    try {
        List<AcpModelInfo> models = List.copyOf(probeModels(codingAgent));
        cacheIfCurrent(key, generation, models);
        ownedProbe.complete(models);
        return models;
    } catch (RuntimeException | Error ex) {
        ownedProbe.completeExceptionally(ex);
        throw ex;
    } finally {
        inFlightProbes.remove(key, ownedProbe);
    }
}

private List<AcpModelInfo> cachedModels(String key) {
    long now = ticker.getAsLong();
    synchronized (cacheLock) {
        CachedCatalog cached = cachedCatalogs.get(key);
        if (cached == null) {
            return null;
        }
        if (now - cached.expiresAtNanos() >= 0) {
            cachedCatalogs.remove(key);
            return null;
        }
        return cached.models();
    }
}

private long generationOf(String key) {
    synchronized (cacheLock) {
        return invalidationGenerations.getOrDefault(key, 0L);
    }
}

private void cacheIfCurrent(String key, long generation, List<AcpModelInfo> models) {
    if (models.isEmpty()) {
        return;
    }
    synchronized (cacheLock) {
        if (generation == invalidationGenerations.getOrDefault(key, 0L)) {
            cachedCatalogs.put(key, new CachedCatalog(
                    models, ticker.getAsLong() + modelCacheTtlNanos));
        }
    }
}
~~~

- [ ] **Step 4: Run the cache-hit test and verify GREEN**

Run the command from Step 2.

Expected: PASS.

- [ ] **Step 5: Write failing expiry, isolation, empty-result, and failure tests**

Use AtomicLong as the injected ticker. Add four tests with these assertions:

~~~java
@Test
void probesAgainAfterTtlExpires() {
    AtomicLong ticker = new AtomicLong();
    AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
            .thenReturn(sessionWithModel("model-a"), sessionWithModel("model-b"));
    AcpProcessLauncher launcher = launcherReturning(connection);
    AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
            launcher, Mockito.mock(AcpProcessManager.class), tempDir,
            Duration.ofSeconds(30), null, Duration.ofDays(1), ticker::get);

    Assertions.assertEquals("model-a", adapter.loadModels("codex").getFirst().modelId());
    ticker.addAndGet(Duration.ofDays(1).toNanos());
    Assertions.assertEquals("model-b", adapter.loadModels("codex").getFirst().modelId());
    Mockito.verify(launcher, Mockito.times(2)).start(
            Mockito.anyString(), Mockito.any(), Mockito.any(UUID.class),
            Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class));
}

@Test
void keepsSeparateEntriesForDifferentAgents() {
    AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
            .thenReturn(sessionWithModel("codex-model"), sessionWithModel("qwen-model"));
    AcpProcessLauncher launcher = launcherReturning(connection);
    AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
            launcher, Mockito.mock(AcpProcessManager.class), tempDir);

    adapter.loadModels("codex");
    adapter.loadModels("qwen");
    adapter.loadModels("codex");

    Mockito.verify(launcher, Mockito.times(2)).start(
            Mockito.anyString(), Mockito.any(), Mockito.any(UUID.class),
            Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class));
}

@Test
void doesNotCacheEmptyCatalog() {
    AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
            .thenReturn(
                    new AcpClientSideConnection.SessionResult(
                            "empty", new AcpClientSideConnection.SessionModelState(List.of(), null)),
                    sessionWithModel("model-a"));
    AcpProcessLauncher launcher = launcherReturning(connection);
    AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
            launcher, Mockito.mock(AcpProcessManager.class), tempDir);

    Assertions.assertTrue(adapter.loadModels("codex").isEmpty());
    Assertions.assertEquals("model-a", adapter.loadModels("codex").getFirst().modelId());
    Mockito.verify(launcher, Mockito.times(2)).start(
            Mockito.anyString(), Mockito.any(), Mockito.any(UUID.class),
            Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class));
}

@Test
void doesNotCacheProbeFailure() {
    AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
    AcpClientSideConnection recovered = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(recovered.newSession(Mockito.any(), Mockito.any(Duration.class)))
            .thenReturn(sessionWithModel("model-a"));
    Mockito.when(launcher.start(
            Mockito.anyString(), Mockito.any(), Mockito.any(UUID.class),
            Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class)))
            .thenThrow(new IllegalStateException("first probe failed"))
            .thenReturn(new AcpProcessLauncher.StartedAcpProcess(
                    "codex-acp", Mockito.mock(Process.class), recovered));
    AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
            launcher, Mockito.mock(AcpProcessManager.class), tempDir);

    Assertions.assertThrows(RunModelException.class, () -> adapter.loadModels("codex"));
    Assertions.assertEquals("model-a", adapter.loadModels("codex").getFirst().modelId());
}
~~~

- [ ] **Step 6: Run the full adapter test class**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest"
~~~

Expected: PASS, including existing cleanup, timeout, and single-flight tests.

- [ ] **Step 7: Commit the TTL cache**

~~~bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java
git commit -m "feat(runtime): cache coding agent model catalogs"
~~~

### Task 2: Add explicit race-safe invalidation

**Files:**
- Modify: backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java:7-9
- Modify: backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java
- Test: backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java

- [ ] **Step 1: Write failing invalidation tests**

Add these tests:

~~~java
@Test
void invalidatingAgentForcesOnlyThatAgentToProbeAgain() {
    AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
            .thenReturn(
                    sessionWithModel("codex-v1"),
                    sessionWithModel("qwen-v1"),
                    sessionWithModel("codex-v2"));
    AcpProcessLauncher launcher = launcherReturning(connection);
    AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
            launcher, Mockito.mock(AcpProcessManager.class), tempDir);

    adapter.loadModels("codex");
    adapter.loadModels("qwen");
    adapter.invalidateModels(" CODEX ");

    Assertions.assertEquals("codex-v2", adapter.loadModels("codex").getFirst().modelId());
    Assertions.assertEquals("qwen-v1", adapter.loadModels("qwen").getFirst().modelId());
    Mockito.verify(launcher, Mockito.times(3)).start(
            Mockito.anyString(), Mockito.any(), Mockito.any(UUID.class),
            Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class));
}

@Test
void invalidatingAllForcesEveryAgentToProbeAgain() {
    AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
            .thenReturn(
                    sessionWithModel("codex-v1"),
                    sessionWithModel("qwen-v1"),
                    sessionWithModel("codex-v2"),
                    sessionWithModel("qwen-v2"));
    AcpProcessLauncher launcher = launcherReturning(connection);
    AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
            launcher, Mockito.mock(AcpProcessManager.class), tempDir);

    adapter.loadModels("codex");
    adapter.loadModels("qwen");
    adapter.invalidateAllModels();

    Assertions.assertEquals("codex-v2", adapter.loadModels("codex").getFirst().modelId());
    Assertions.assertEquals("qwen-v2", adapter.loadModels("qwen").getFirst().modelId());
    Mockito.verify(launcher, Mockito.times(4)).start(
            Mockito.anyString(), Mockito.any(), Mockito.any(UUID.class),
            Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class));
}
~~~

- [ ] **Step 2: Run the invalidation tests and verify RED**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest.invalidating*"
~~~

Expected: compilation fails because invalidation operations do not exist.

- [ ] **Step 3: Add invalidation operations**

Change CodingAgentModelCatalogPort to:

~~~java
public interface CodingAgentModelCatalogPort {
    List<AcpModelInfo> loadModels(String codingAgent);

    default void invalidateModels(String codingAgent) {
    }

    default void invalidateAllModels() {
    }
}
~~~

Default methods keep StubCodingAgentModelCatalogAdapter and test fakes source-compatible.

Override in AcpCodingAgentModelCatalogAdapter:

~~~java
@Override
public void invalidateModels(String codingAgent) {
    String key = TextUtil.normalize(codingAgent);
    synchronized (cacheLock) {
        invalidationGenerations.merge(key, 1L, Long::sum);
        cachedCatalogs.remove(key);
        inFlightProbes.remove(key);
    }
}

@Override
public void invalidateAllModels() {
    synchronized (cacheLock) {
        cachedCatalogs.clear();
        inFlightProbes.keySet().forEach(key ->
                invalidationGenerations.merge(key, 1L, Long::sum));
        inFlightProbes.clear();
    }
}
~~~

- [ ] **Step 4: Run invalidation tests and verify GREEN**

Run the command from Step 2.

Expected: PASS.

- [ ] **Step 5: Write the failing invalidation-during-probe test**

Add this test. It starts the replacement request before releasing the invalidated probe, proving that the next request does not join the stale future:

~~~java
@Test
void invalidationDuringProbeStartsFreshProbeAndPreventsStaleRepopulation() throws Exception {
    CountDownLatch staleProbeStarted = new CountDownLatch(1);
    CountDownLatch releaseStaleProbe = new CountDownLatch(1);
    AcpClientSideConnection staleConnection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(staleConnection.newSession(Mockito.any(), Mockito.any(Duration.class)))
            .thenAnswer(invocation -> {
                staleProbeStarted.countDown();
                releaseStaleProbe.await(1, TimeUnit.SECONDS);
                return sessionWithModel("stale-model");
            });
    AcpClientSideConnection freshConnection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(freshConnection.newSession(Mockito.any(), Mockito.any(Duration.class)))
            .thenReturn(sessionWithModel("fresh-model"));
    AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
    Mockito.when(launcher.start(
            Mockito.anyString(), Mockito.any(), Mockito.any(UUID.class),
            Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class)))
            .thenReturn(
                    new AcpProcessLauncher.StartedAcpProcess(
                            "stale", Mockito.mock(Process.class), staleConnection),
                    new AcpProcessLauncher.StartedAcpProcess(
                            "fresh", Mockito.mock(Process.class), freshConnection));
    AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
            launcher, Mockito.mock(AcpProcessManager.class), tempDir);

    CompletableFuture<List<AcpModelInfo>> stale = CompletableFuture.supplyAsync(
            () -> adapter.loadModels("codex"));
    Assertions.assertTrue(staleProbeStarted.await(1, TimeUnit.SECONDS));
    adapter.invalidateModels("codex");
    CompletableFuture<List<AcpModelInfo>> fresh = CompletableFuture.supplyAsync(
            () -> adapter.loadModels("codex"));
    Assertions.assertEquals("fresh-model", fresh.get(1, TimeUnit.SECONDS).getFirst().modelId());
    releaseStaleProbe.countDown();

Assertions.assertEquals("stale-model", stale.join().getFirst().modelId());
Assertions.assertEquals("fresh-model", adapter.loadModels("codex").getFirst().modelId());
Mockito.verify(launcher, Mockito.times(2)).start(
        Mockito.anyString(), Mockito.any(), Mockito.any(UUID.class),
        Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class));
}
~~~

The first caller may receive its own result, but the invalidated in-flight result must not repopulate the cache.

- [ ] **Step 6: Run the full adapter suite**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest"
~~~

Expected: PASS.

- [ ] **Step 7: Commit explicit invalidation**

~~~bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java
git commit -m "feat(runtime): invalidate cached model catalogs"
~~~

### Task 3: Refresh before execution and invalidate after runtime rejection

**Files:**
- Modify: backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java:42-61
- Test: backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java
- Modify: backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java:61-165,263-279
- Test: backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java

- [ ] **Step 1: Write failing one-time pre-execution refresh tests**

Add to RunModelResolutionServiceTest:

~~~java
@Test
void refreshesCatalogOnceWhenRequestedModelIsMissing() {
    Mockito.when(catalogPort.loadModels("codex"))
            .thenReturn(
                    List.of(new AcpModelInfo("model-a", "Model A", null)),
                    List.of(new AcpModelInfo("model-b", "Model B", null)));

    RunModelResolution result = service.resolve(
            FlowModel.builder().nodes(List.of()).build(),
            "codex", "model-b", false);

    Assertions.assertEquals("model-b", result.selectedModel());
    Mockito.verify(catalogPort).invalidateModels("codex");
    Mockito.verify(catalogPort, Mockito.times(2)).loadModels("codex");
}

@Test
void rejectsAfterOneRefreshWhenRequestedModelRemainsMissing() {
    Mockito.when(catalogPort.loadModels("codex"))
            .thenReturn(List.of(new AcpModelInfo("model-a", "Model A", null)));

    RunModelException exception = Assertions.assertThrows(
            RunModelException.class,
            () -> service.resolve(
                    FlowModel.builder().nodes(List.of()).build(),
                    "codex", "model-b", false));

    Assertions.assertEquals("RUN_MODEL_UNAVAILABLE", exception.getErrorCode());
    Mockito.verify(catalogPort).invalidateModels("codex");
    Mockito.verify(catalogPort, Mockito.times(2)).loadModels("codex");
}
~~~

- [ ] **Step 2: Run resolution tests and verify RED**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest"
~~~

Expected: the refresh-success test throws RUN_MODEL_UNAVAILABLE and the persistent-rejection test sees one load.

- [ ] **Step 3: Implement exactly one pure resolution retry**

Add:

~~~java
public void invalidateModels(String codingAgent) {
    catalogPort.invalidateModels(codingAgent);
}

public void invalidateAllModels() {
    catalogPort.invalidateAllModels();
}
~~~

Replace the agent-loading resolve overload with:

~~~java
public RunModelResolution resolve(
        FlowModel flow,
        String codingAgent,
        String requestedModel,
        boolean explicitConfirmation
) {
    try {
        return resolve(flow, loadModels(codingAgent), requestedModel, explicitConfirmation);
    } catch (RunModelException ex) {
        if (!"RUN_MODEL_UNAVAILABLE".equals(ex.getErrorCode())) {
            throw ex;
        }
        invalidateModels(codingAgent);
        return resolve(flow, loadModels(codingAgent), requestedModel, explicitConfirmation);
    }
}
~~~

Do not add a loop. The second pure resolve call propagates a persistent mismatch.

- [ ] **Step 4: Run RunModelResolutionServiceTest and verify GREEN**

Run the command from Step 2.

Expected: PASS, including the existing pure-list rejection test.

- [ ] **Step 5: Extend the existing runtime model rejection test**

Add a RunModelResolutionService mock to AiNodeExecutionServiceTest setUp, pass it immediately after settingsService in both constructor calls, then extend the existing RUN_MODEL_UNAVAILABLE assertions:

~~~java
Mockito.verify(runModelResolutionService).invalidateModels("codex");
Mockito.verify(acpRuntimePort, Mockito.times(1)).executeNodeTurn(Mockito.any());
~~~

- [ ] **Step 6: Run the runtime rejection test and verify RED**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest.executePreservesUnavailableModelErrorWhenLoadingExistingSession"
~~~

Expected: FAIL because no invalidation occurs; executeNodeTurn is still invoked once.

- [ ] **Step 7: Invalidate before preserving the node failure**

Add RunModelResolutionService as a constructor dependency and field in AiNodeExecutionService. Preserve both existing constructor shapes by adding the dependency to each and forwarding it in the delegating constructor.

Change only the existing error branch:

~~~java
if ("RUN_MODEL_UNAVAILABLE".equals(ex.getErrorCode())) {
    runModelResolutionService.invalidateModels(strategy.codingAgent());
    throw new RunStepService.NodeFailureException(
            ex.getErrorCode(),
            ex.getMessage(),
            false,
            ex.getDetails());
}
~~~

Do not invoke executeNodeTurn again.

- [ ] **Step 8: Run both service test classes**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest" --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"
~~~

Expected: PASS.

- [ ] **Step 9: Commit resolution and runtime invalidation**

~~~bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java
git commit -m "fix(runtime): refresh stale model catalogs"
~~~

### Task 4: Invalidate after catalog-affecting settings changes

**Files:**
- Modify: backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsUpdatedEvent.java:1-4
- Modify: backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java:150-307,292-307
- Test: backend/src/test/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssemblerTest.java
- Modify: backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java
- Test: backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java

- [ ] **Step 1: Write failing fingerprint tests**

Add to RuntimeSettingsAssemblerTest:

~~~java
@Test
void modelCatalogFingerprintIncludesEveryCatalogInput() {
    var baseline = new RuntimeSettingsAssembler.ModelCatalogFingerprint(
            "codex", "codex-acp", "{}", true, true);

    Assertions.assertAll(
            () -> Assertions.assertNotEquals(baseline,
                    new RuntimeSettingsAssembler.ModelCatalogFingerprint(
                            "qwen", "codex-acp", "{}", true, true)),
            () -> Assertions.assertNotEquals(baseline,
                    new RuntimeSettingsAssembler.ModelCatalogFingerprint(
                            "codex", "other", "{}", true, true)),
            () -> Assertions.assertNotEquals(baseline,
                    new RuntimeSettingsAssembler.ModelCatalogFingerprint(
                            "codex", "codex-acp", "{\"model\":1}", true, true)),
            () -> Assertions.assertNotEquals(baseline,
                    new RuntimeSettingsAssembler.ModelCatalogFingerprint(
                            "codex", "codex-acp", "{}", false, true)),
            () -> Assertions.assertNotEquals(baseline,
                    new RuntimeSettingsAssembler.ModelCatalogFingerprint(
                            "codex", "codex-acp", "{}", true, false)));
}

@Test
void modelCatalogFingerprintDoesNotContainDefaultCodingModel() {
    Assertions.assertArrayEquals(
            new String[]{
                    "codingAgent",
                    "agentLaunchCommand",
                    "agentSettingsJson",
                    "agentSettingsJsonEnabled",
                    "agentLoginShellEnabled"
            },
            Arrays.stream(RuntimeSettingsAssembler.ModelCatalogFingerprint.class.getRecordComponents())
                    .map(RecordComponent::getName)
                    .toArray(String[]::new));
}
~~~

Import java.lang.reflect.RecordComponent and java.util.Arrays.

- [ ] **Step 2: Run assembler tests and verify RED**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.RuntimeSettingsAssemblerTest"
~~~

Expected: compilation fails because ModelCatalogFingerprint does not exist.

- [ ] **Step 3: Add the focused fingerprint and event flag**

Change the event to:

~~~java
public record RuntimeSettingsUpdatedEvent(boolean modelCatalogChanged) {
}
~~~

Add this package-visible nested record to RuntimeSettingsAssembler:

~~~java
record ModelCatalogFingerprint(
        String codingAgent,
        String agentLaunchCommand,
        String agentSettingsJson,
        boolean agentSettingsJsonEnabled,
        boolean agentLoginShellEnabled
) {
    static ModelCatalogFingerprint from(SettingsService.RuntimeSettings settings) {
        return new ModelCatalogFingerprint(
                settings.codingAgent(),
                settings.agentLaunchCommand(),
                settings.agentSettingsJson(),
                settings.agentSettingsJsonEnabled(),
                settings.agentLoginShellEnabled());
    }
}
~~~

At the start of the full updateRuntimeSettings overload capture:

~~~java
ModelCatalogFingerprint modelCatalogBefore =
        ModelCatalogFingerprint.from(getRuntimeSettings());
~~~

Replace the final event/return block with:

~~~java
SettingsService.RuntimeSettings updated = getRuntimeSettings();
boolean modelCatalogChanged =
        !modelCatalogBefore.equals(ModelCatalogFingerprint.from(updated));
if (eventPublisher != null) {
    eventPublisher.publishEvent(new RuntimeSettingsUpdatedEvent(modelCatalogChanged));
}
return updated;
~~~

The fingerprint intentionally excludes defaultCodingModel and unrelated runtime settings.

- [ ] **Step 4: Run assembler and settings regression tests**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.RuntimeSettingsAssemblerTest" --tests "ru.hgd.sdlc.application.settings.SettingsServiceTest"
~~~

Expected: PASS. Existing scheduler listeners compile because they only consume the event.

- [ ] **Step 5: Write failing event invalidation tests**

Add to RunModelResolutionServiceTest:

~~~java
@Test
void invalidatesAllCatalogsAfterModelConfigurationChange() {
    service.onRuntimeSettingsUpdated(new RuntimeSettingsUpdatedEvent(true));
    Mockito.verify(catalogPort).invalidateAllModels();
}

@Test
void keepsCatalogAfterDefaultOnlyOrUnrelatedSettingsChange() {
    service.onRuntimeSettingsUpdated(new RuntimeSettingsUpdatedEvent(false));
    Mockito.verify(catalogPort, Mockito.never()).invalidateAllModels();
}
~~~

- [ ] **Step 6: Run resolution tests and verify RED**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest"
~~~

Expected: compilation fails because the event handler does not exist.

- [ ] **Step 7: Handle the event after transaction commit**

Import RuntimeSettingsUpdatedEvent, TransactionPhase, and TransactionalEventListener. Add:

~~~java
@TransactionalEventListener(
        phase = TransactionPhase.AFTER_COMMIT,
        fallbackExecution = true)
public void onRuntimeSettingsUpdated(RuntimeSettingsUpdatedEvent event) {
    if (event != null && event.modelCatalogChanged()) {
        invalidateAllModels();
    }
}
~~~

- [ ] **Step 8: Run settings and resolution suites**

~~~bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.*" --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest"
~~~

Expected: PASS. A false event keeps catalog entries; a true event clears all entries after commit.

- [ ] **Step 9: Commit settings-driven invalidation**

~~~bash
git add backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsUpdatedEvent.java backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java backend/src/test/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssemblerTest.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java
git commit -m "feat(settings): invalidate model cache on agent changes"
~~~

### Task 5: Full verification

**Files:**
- Verify: backend/src/main/java/ru/hgd/sdlc
- Verify: backend/src/test/java/ru/hgd/sdlc
- Modify only after explicit behavior change: docs/superpowers/specs/2026-09-10-coding-agent-model-catalog-cache-design.md

- [ ] **Step 1: Run the complete backend suite**

~~~bash
cd backend && ./gradlew test
~~~

Expected: BUILD SUCCESSFUL with all JUnit tests passing.

- [ ] **Step 2: Run the production build**

~~~bash
cd backend && ./gradlew build
~~~

Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Inspect the final diff**

~~~bash
git diff --check
git status --short
git diff --stat HEAD~3..HEAD
~~~

Expected:

- git diff --check prints nothing;
- the pre-existing user change in frontend/package-lock.json remains untouched and unstaged;
- no assistant-chat, gate-chat, or frontend source file appears in the feature commits;
- no private runtime workspace is added.

- [ ] **Step 4: Record acceptance evidence in the handoff**

~~~text
- catalog hit within 24h: adapter cache-hit test
- refresh after 24h: adapter expiry test
- flow/settings/benchmark sharing: existing consumers use the same cached port
- RUN_MODEL_UNAVAILABLE: invalidates once, node remains failed, one ACP turn
- settings changes: fingerprinted event excludes default_coding_model
- API, frontend, assistant chat, and gate chat behavior: unchanged
~~~

- [ ] **Step 5: Update the design document only if approved behavior changed**

If implementation matches the design, make no documentation commit. If the user explicitly approves a behavior change, update only the affected design section, run git diff --check, and commit:

~~~bash
git add docs/superpowers/specs/2026-09-10-coding-agent-model-catalog-cache-design.md
git commit -m "docs(runtime): align model cache design"
~~~
