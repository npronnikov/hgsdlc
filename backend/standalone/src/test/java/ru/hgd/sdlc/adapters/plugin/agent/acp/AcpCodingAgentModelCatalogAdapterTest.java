package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpModelProbeException;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.service.OwnedAcpProcessState;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AcpCodingAgentModelCatalogAdapterTest {
    @TempDir
    Path tempDir;

    @Test
    void workerProbePreservesTheStageOfAnAcpInitializationFailure() {
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.startTransient(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.anyList(),
                        Mockito.anyMap(), Mockito.any(Duration.class)))
                .thenThrow(new AcpProcessLauncher.InitializationFailure(
                        new AcpRuntimeException("ACP_CALL_FAILED", "handshake rejected")));
        var probe = new AcpAgentModelProbe(launcher, Mockito.mock(AcpProcessManager.class), tempDir,
                Duration.ofSeconds(2), null);
        assertThatThrownBy(() -> probe.probeModels("qwen"))
                .isInstanceOfSatisfying(AcpModelProbeException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(AcpModelProbeException.Reason.ACP_INITIALIZE_FAILED));
    }

    @Test
    void apiRoleNeverFallsBackToAcpEvenWithoutSharedCatalog() {
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        var manager = Mockito.mock(AcpProcessManager.class);
        new ApplicationContextRunner()
                .withInitializer(context -> context.getBeanFactory().setConversionService(
                        ApplicationConversionService.getSharedInstance()))
                .withUserConfiguration(AcpCodingAgentModelCatalogAdapter.class)
                .withBean(AcpProcessLauncher.class, () -> launcher)
                .withBean(AcpProcessManager.class, () -> manager)
                .withBean(OwnedAcpProcessState.class, () -> Mockito.mock(OwnedAcpProcessState.class))
                .withBean(RunWorkspaceBootstrap.class, () -> Mockito.mock(RunWorkspaceBootstrap.class))
                .withPropertyValues("hgsdlc.application.role=api")
                .run(context -> {
                    var adapter = context.getBean(AcpCodingAgentModelCatalogAdapter.class);
                    Mockito.clearInvocations(launcher, manager);
                    Assertions.assertThrows(RunModelException.class,
                            () -> adapter.loadModels("qwen"));
                    Mockito.verifyNoInteractions(launcher, manager);
                });
    }

    @Test
    void reusesNonEmptyCatalogWithinTtl() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(sessionWithModel("model-a"));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir
        );

        List<AcpModelInfo> first = adapter.loadModels(" codex ");
        List<AcpModelInfo> second = adapter.loadModels("codex");

        Assertions.assertEquals(first, second);
        Assertions.assertThrows(
                UnsupportedOperationException.class,
                () -> second.add(new AcpModelInfo("model-b", "Model B", null))
        );
        Mockito.verify(launcher, Mockito.times(1)).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void probesAgainAfterTtlExpires() {
        AtomicLong ticker = new AtomicLong();
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(sessionWithModel("model-a"), sessionWithModel("model-b"));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30),
                null,
                Duration.ofDays(1),
                ticker::get
        );

        Assertions.assertEquals("model-a", adapter.loadModels("codex").getFirst().modelId());
        ticker.addAndGet(Duration.ofDays(1).toNanos());
        Assertions.assertEquals("model-b", adapter.loadModels("codex").getFirst().modelId());
        Mockito.verify(launcher, Mockito.times(2)).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void doesNotRefreshCatalogYoungerThanConfiguredMinimumAge() {
        AtomicLong ticker = new AtomicLong();
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(sessionWithModel("model-a"));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30),
                null,
                Duration.ofDays(1),
                Duration.ofHours(1),
                ticker::get
        );

        adapter.loadModels("codex");
        ticker.addAndGet(Duration.ofHours(1).toNanos() - 1);
        Optional<List<AcpModelInfo>> refreshed = adapter.refreshModelsIfDue("codex");

        Assertions.assertTrue(refreshed.isEmpty());
        Mockito.verify(launcher, Mockito.times(1)).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void refreshesCatalogAtMinimumAgeAndResetsLoadedAt() {
        AtomicLong ticker = new AtomicLong();
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(sessionWithModel("model-a"), sessionWithModel("model-b"));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30),
                null,
                Duration.ofDays(1),
                Duration.ofMinutes(45),
                ticker::get
        );

        adapter.loadModels("codex");
        ticker.addAndGet(Duration.ofMinutes(45).toNanos());

        List<AcpModelInfo> refreshed = adapter.refreshModelsIfDue("codex").orElseThrow();

        Assertions.assertEquals("model-b", refreshed.getFirst().modelId());
        Assertions.assertEquals("model-b", adapter.loadModels("codex").getFirst().modelId());
        Assertions.assertTrue(adapter.refreshModelsIfDue("codex").isEmpty());
        Mockito.verify(launcher, Mockito.times(2)).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void failedRefreshRetainsCatalogAndStartsCooldown() {
        AtomicLong ticker = new AtomicLong();
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(sessionWithModel("model-a"));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        )).thenThrow(new IllegalStateException("refresh failed"));
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30),
                null,
                Duration.ofDays(1),
                Duration.ofHours(1),
                ticker::get
        );

        adapter.loadModels("codex");
        ticker.addAndGet(Duration.ofHours(1).toNanos());

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> adapter.refreshModelsIfDue("codex")
        );

        Assertions.assertEquals("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE", exception.getErrorCode());
        Assertions.assertEquals("model-a", adapter.loadModels("codex").getFirst().modelId());
        Assertions.assertTrue(adapter.refreshModelsIfDue("codex").isEmpty());
        Mockito.verify(launcher, Mockito.times(2)).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void emptyRefreshRetainsCatalogAndStartsCooldown() {
        AtomicLong ticker = new AtomicLong();
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(
                        sessionWithModel("model-a"),
                        new AcpClientSideConnection.SessionResult(
                                "empty",
                                new AcpClientSideConnection.SessionModelState(List.of(), null)
                        )
                );
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30),
                null,
                Duration.ofDays(1),
                Duration.ofHours(1),
                ticker::get
        );

        adapter.loadModels("codex");
        ticker.addAndGet(Duration.ofHours(1).toNanos());

        List<AcpModelInfo> refreshed = adapter.refreshModelsIfDue("codex").orElseThrow();

        Assertions.assertTrue(refreshed.isEmpty());
        Assertions.assertEquals("model-a", adapter.loadModels("codex").getFirst().modelId());
        Assertions.assertTrue(adapter.refreshModelsIfDue("codex").isEmpty());
        Mockito.verify(launcher, Mockito.times(2)).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void concurrentDueRefreshRequestsStartAtMostOneProbe() throws Exception {
        AtomicLong ticker = new AtomicLong();
        AcpClientSideConnection initialConnection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(initialConnection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(sessionWithModel("model-a"));
        CountDownLatch refreshStarted = new CountDownLatch(1);
        CountDownLatch releaseRefresh = new CountDownLatch(1);
        AcpClientSideConnection refreshConnection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(refreshConnection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenAnswer(invocation -> {
                    refreshStarted.countDown();
                    releaseRefresh.await(1, TimeUnit.SECONDS);
                    return sessionWithModel("model-b");
                });
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(
                new AcpProcessLauncher.StartedAcpProcess(
                        "initial", Mockito.mock(Process.class), initialConnection),
                new AcpProcessLauncher.StartedAcpProcess(
                        "refresh", Mockito.mock(Process.class), refreshConnection)
        );
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30),
                null,
                Duration.ofDays(1),
                Duration.ofHours(1),
                ticker::get
        );
        adapter.loadModels("codex");
        ticker.addAndGet(Duration.ofHours(1).toNanos());

        CompletableFuture<Optional<List<AcpModelInfo>>> first = CompletableFuture.supplyAsync(
                () -> adapter.refreshModelsIfDue("codex")
        );
        Assertions.assertTrue(refreshStarted.await(1, TimeUnit.SECONDS));

        Optional<List<AcpModelInfo>> second = adapter.refreshModelsIfDue("codex");
        releaseRefresh.countDown();

        Assertions.assertTrue(second.isEmpty());
        Assertions.assertEquals("model-b", first.get(1, TimeUnit.SECONDS).orElseThrow().getFirst().modelId());
        Mockito.verify(launcher, Mockito.times(2)).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void invalidationDuringRefreshPreventsStaleRepopulation() throws Exception {
        AtomicLong ticker = new AtomicLong();
        AcpClientSideConnection initialConnection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(initialConnection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(sessionWithModel("initial-model"));
        CountDownLatch refreshStarted = new CountDownLatch(1);
        CountDownLatch releaseRefresh = new CountDownLatch(1);
        AcpClientSideConnection staleRefreshConnection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(staleRefreshConnection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenAnswer(invocation -> {
                    refreshStarted.countDown();
                    releaseRefresh.await(1, TimeUnit.SECONDS);
                    return sessionWithModel("stale-refresh-model");
                });
        AcpClientSideConnection freshConnection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(freshConnection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(sessionWithModel("fresh-model"));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(
                new AcpProcessLauncher.StartedAcpProcess(
                        "initial", Mockito.mock(Process.class), initialConnection),
                new AcpProcessLauncher.StartedAcpProcess(
                        "stale-refresh", Mockito.mock(Process.class), staleRefreshConnection),
                new AcpProcessLauncher.StartedAcpProcess(
                        "fresh", Mockito.mock(Process.class), freshConnection)
        );
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30),
                null,
                Duration.ofDays(1),
                Duration.ofHours(1),
                ticker::get
        );
        adapter.loadModels("codex");
        ticker.addAndGet(Duration.ofHours(1).toNanos());

        CompletableFuture<Optional<List<AcpModelInfo>>> staleRefresh = CompletableFuture.supplyAsync(
                () -> adapter.refreshModelsIfDue("codex")
        );
        Assertions.assertTrue(refreshStarted.await(1, TimeUnit.SECONDS));
        adapter.invalidateModels("codex");
        releaseRefresh.countDown();

        Assertions.assertEquals(
                "stale-refresh-model",
                staleRefresh.get(1, TimeUnit.SECONDS).orElseThrow().getFirst().modelId()
        );
        Assertions.assertEquals("fresh-model", adapter.loadModels("codex").getFirst().modelId());
        Assertions.assertEquals("fresh-model", adapter.loadModels("codex").getFirst().modelId());
        Mockito.verify(launcher, Mockito.times(3)).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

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
        Mockito.when(launcher.startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(
                new AcpProcessLauncher.StartedAcpProcess(
                        "stale", Mockito.mock(Process.class), staleConnection),
                new AcpProcessLauncher.StartedAcpProcess(
                        "fresh", Mockito.mock(Process.class), freshConnection)
        );
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir
        );

        CompletableFuture<List<AcpModelInfo>> stale = CompletableFuture.supplyAsync(
                () -> adapter.loadModels("codex")
        );
        Assertions.assertTrue(staleProbeStarted.await(1, TimeUnit.SECONDS));
        adapter.invalidateModels("codex");
        CompletableFuture<List<AcpModelInfo>> fresh = CompletableFuture.supplyAsync(
                () -> adapter.loadModels("codex")
        );
        Assertions.assertEquals("fresh-model", fresh.get(1, TimeUnit.SECONDS).getFirst().modelId());
        releaseStaleProbe.countDown();

        Assertions.assertEquals("stale-model", stale.get(1, TimeUnit.SECONDS).getFirst().modelId());
        Assertions.assertEquals("fresh-model", adapter.loadModels("codex").getFirst().modelId());
        Mockito.verify(launcher, Mockito.times(2)).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void loadsOrderedModelsAndAlwaysStopsProbe() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class))).thenReturn(new AcpClientSideConnection.SessionResult(
                "session-1",
                new AcpClientSideConnection.SessionModelState(
                        List.of(
                                new AcpClientSideConnection.ModelInfo("model-a", "Model A", "first"),
                                new AcpClientSideConnection.ModelInfo("model-b", "Model B", "second")
                        ),
                        "model-a"
                )
        ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(started);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir
        );

        List<AcpModelInfo> result = adapter.loadModels("codex");

        Assertions.assertEquals(List.of("model-a", "model-b"), result.stream().map(AcpModelInfo::modelId).toList());
        Mockito.verify(processManager).acquireTransientSlot();
        Mockito.verify(launcher).stop(started);
        Mockito.verify(processManager).releaseTransientSlot(Mockito.any());
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void materializesRuntimeAgentSettingsBeforeStartingProbe() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(List.of(), null)
                ));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        RunWorkspaceBootstrap workspaceBootstrap = Mockito.mock(RunWorkspaceBootstrap.class);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30),
                workspaceBootstrap
        );

        adapter.loadModels("codex");

        var order = Mockito.inOrder(workspaceBootstrap, launcher);
        order.verify(workspaceBootstrap).materializeAgentSettingsJson(Mockito.eq("codex"), Mockito.any(Path.class));
        order.verify(launcher).startTransient(
                Mockito.eq("codex"),
                Mockito.any(Path.class),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void sharesOneInFlightProbeForConcurrentRequestsToSameAgent() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(
                                List.of(new AcpClientSideConnection.ModelInfo("model-a", "Model A", null)),
                                "model-a"
                        )
                ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        CountDownLatch concurrentStarts = new CountDownLatch(2);
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenAnswer(invocation -> {
            concurrentStarts.countDown();
            concurrentStarts.await(250, TimeUnit.MILLISECONDS);
            return started;
        });
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir
        );

        CompletableFuture<List<AcpModelInfo>> first = CompletableFuture.supplyAsync(() -> adapter.loadModels("codex"));
        CompletableFuture<List<AcpModelInfo>> second = CompletableFuture.supplyAsync(() -> adapter.loadModels("codex"));

        Assertions.assertEquals(List.of("model-a"), first.join().stream().map(AcpModelInfo::modelId).toList());
        Assertions.assertEquals(List.of("model-a"), second.join().stream().map(AcpModelInfo::modelId).toList());
        Mockito.verify(launcher, Mockito.times(1)).startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
        Mockito.verify(processManager, Mockito.times(1)).acquireTransientSlot();
        Mockito.verify(processManager, Mockito.times(1)).releaseTransientSlot(Mockito.any());
    }

    @Test
    void completesWaitingRequestsWhenSharedProbeFailsWithError() throws Exception {
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        CountDownLatch probeEntered = new CountDownLatch(1);
        CountDownLatch failProbe = new CountDownLatch(1);
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenAnswer(invocation -> {
            probeEntered.countDown();
            failProbe.await(1, TimeUnit.SECONDS);
            throw new AssertionError("probe failed");
        });
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir
        );

        CompletableFuture<List<AcpModelInfo>> first = CompletableFuture.supplyAsync(() -> adapter.loadModels("codex"));
        Assertions.assertTrue(probeEntered.await(1, TimeUnit.SECONDS));
        CompletableFuture<List<AcpModelInfo>> second = CompletableFuture.supplyAsync(() -> adapter.loadModels("codex"));
        failProbe.countDown();

        ExecutionException firstFailure = Assertions.assertThrows(
                ExecutionException.class,
                () -> first.get(1, TimeUnit.SECONDS)
        );
        ExecutionException secondFailure = Assertions.assertThrows(
                ExecutionException.class,
                () -> second.get(1, TimeUnit.SECONDS)
        );
        Assertions.assertInstanceOf(AssertionError.class, firstFailure.getCause());
        Assertions.assertInstanceOf(AssertionError.class, secondFailure.getCause());
    }

    @Test
    void wrapsProtocolFailureAndStillReleasesResources() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class))).thenThrow(
                new AcpRuntimeException("ACP_REQUEST_FAILED", "secret /tmp/workspace command")
        );
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "secret-command",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(started);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir
        );

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> adapter.loadModels("codex")
        );

        Assertions.assertEquals("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE", exception.getErrorCode());
        Assertions.assertFalse(exception.getMessage().contains("secret-command"));
        Assertions.assertFalse(exception.getMessage().contains("/tmp/workspace"));
        Mockito.verify(launcher).stop(started);
        Mockito.verify(processManager).releaseTransientSlot(Mockito.any());
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void rethrowsProcessLimitReachedInsteadOfMaskingItAsCatalogUnavailable() throws Exception {
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        Mockito.doThrow(new AcpProcessLimitReachedException(
                "ACP process limit reached",
                Map.of("max_live_processes", 5, "live_processes", 5, "process_kind", "model_probe")
        )).when(processManager).acquireTransientSlot();
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir
        );

        AcpProcessLimitReachedException exception = Assertions.assertThrows(
                AcpProcessLimitReachedException.class,
                () -> adapter.loadModels("codex")
        );

        Assertions.assertEquals("ACP_PROCESS_LIMIT_REACHED", exception.getErrorCode());
        Mockito.verify(launcher, Mockito.never()).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(Duration.class)
        );
        Mockito.verify(processManager, Mockito.never()).releaseTransientSlot(Mockito.any());
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void treatsMissingSessionModelStateAsEmptyCatalog() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30)
        );

        Assertions.assertEquals(List.of(), adapter.loadModels("codex"));
    }

    @Test
    void treatsMissingAvailableModelsAsEmptyCatalog() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(null, null)
                ));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30)
        );

        Assertions.assertEquals(List.of(), adapter.loadModels("codex"));
    }

    @Test
    void ignoresNullEntriesInAvailableModels() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(
                                Arrays.asList(
                                        null,
                                        new AcpClientSideConnection.ModelInfo("model-a", "Model A", null)
                                ),
                                "model-a"
                        )
                ));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30)
        );

        List<AcpModelInfo> models = adapter.loadModels("codex");

        Assertions.assertEquals(List.of("model-a"), models.stream().map(AcpModelInfo::modelId).toList());
    }

    @Test
    void sharesOneDeadlineAcrossInitializationAndSessionCreation() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(List.of(), null)
                ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenAnswer(invocation -> {
            Thread.sleep(20);
            return started;
        });
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir,
                Duration.ofMillis(200)
        );

        adapter.loadModels("codex");

        org.mockito.ArgumentCaptor<Duration> initializeTimeout = org.mockito.ArgumentCaptor.forClass(Duration.class);
        org.mockito.ArgumentCaptor<Duration> sessionTimeout = org.mockito.ArgumentCaptor.forClass(Duration.class);
        Mockito.verify(launcher).startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                initializeTimeout.capture()
        );
        Mockito.verify(connection).newSession(Mockito.any(), sessionTimeout.capture());
        Assertions.assertTrue(sessionTimeout.getValue().compareTo(initializeTimeout.getValue()) < 0);
    }

    @Test
    void logsProcessAndWorkspaceCleanupFailures() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(List.of(), null)
                ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(started);
        Mockito.doThrow(new IllegalStateException("stop failed")).when(launcher).stop(started);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir
        );
        Logger logger = (Logger) LoggerFactory.getLogger(TransientAcpProcess.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try (MockedStatic<FileSystemUtils> cleanup = Mockito.mockStatic(FileSystemUtils.class)) {
            cleanup.when(() -> FileSystemUtils.deleteRecursively(Mockito.any(Path.class)))
                    .thenThrow(new IOException("delete failed"));

            Assertions.assertEquals(List.of(), adapter.loadModels("codex"));
        } finally {
            logger.detachAppender(appender);
        }

        List<String> warnings = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        Assertions.assertTrue(warnings.stream().anyMatch(message -> message.contains("process cleanup failed")));
        Assertions.assertTrue(warnings.stream().anyMatch(message -> message.contains("workspace cleanup failed")));
        Mockito.verify(processManager).releaseTransientSlot(Mockito.any());
    }

    @Test
    void unconfirmedManagedProbeRetainsWorkspaceAndCapacity() {
        var connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session", new AcpClientSideConnection.SessionModelState(List.of(), null)));
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        var processManager = Mockito.mock(AcpProcessManager.class);
        var slot = UUID.randomUUID();
        Mockito.when(processManager.acquireTransientSlot()).thenReturn(slot);
        var started = new AcpProcessLauncher.StartedAcpProcess("codex-acp", Mockito.mock(Process.class), connection);
        var workspace = org.mockito.ArgumentCaptor.forClass(Path.class);
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"), workspace.capture(), Mockito.any(UUID.class), Mockito.eq(List.of()),
                Mockito.eq(Map.of()), Mockito.any(Duration.class))).thenReturn(started);
        Mockito.when(launcher.hasManagedGroup(started.process())).thenReturn(true);
        Mockito.doThrow(AcpCompletionBarrier.error("STOP_UNCONFIRMED", "missing exit proof"))
                .when(launcher).stop(started);
        var adapter = new AcpCodingAgentModelCatalogAdapter(launcher, processManager, tempDir);

        Assertions.assertThrows(ru.hgd.sdlc.application.execution.exception.RunModelException.class,
                () -> adapter.loadModels("codex"));

        Mockito.verify(processManager, Mockito.never()).releaseTransientSlot(slot);
        Assertions.assertTrue(Files.isDirectory(workspace.getValue()));
    }

    private AcpProcessLauncher launcherReturning(AcpClientSideConnection connection) {
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        ));
        return launcher;
    }

    private AcpClientSideConnection.SessionResult sessionWithModel(String modelId) {
        return new AcpClientSideConnection.SessionResult(
                "session-" + modelId,
                new AcpClientSideConnection.SessionModelState(
                        List.of(new AcpClientSideConnection.ModelInfo(modelId, modelId, null)),
                        modelId
                )
        );
    }
}
