package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.context.ApplicationEventPublisher;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.event.AcpSlotFreedEvent;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.support.AcpShellFixture;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

class AcpProcessManagerTest {
    @TempDir
    Path tempDir;

    @Test
    void poolSnapshotCountsEachOccupiedSlotOnce() {
        var settings = Mockito.mock(AcpProcessSettings.class);
        Mockito.when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(6, 2, 2));
        var runs = Mockito.mock(ExecutionRunRepository.class);
        var ordinary = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.QUEUED).build();
        var candidate = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.QUEUED)
                .launchSource(RunLaunchSource.BENCHMARK).build();
        Mockito.when(runs.findById(ordinary.getId())).thenReturn(Optional.of(ordinary));
        Mockito.when(runs.findById(candidate.getId())).thenReturn(Optional.of(candidate));
        var mapper = new ObjectMapper();
        var manager = new AcpProcessManager(settings, Mockito.mock(RunWorkspacePaths.class), new WorkerRunProcessStateService(runs), mapper,
                Mockito.mock(ApplicationEventPublisher.class), new AcpProcessLauncher(settings, mapper),
                Duration.ofMillis(300));

        Assertions.assertTrue(manager.reserveRunSlot(ordinary.getId()));
        Assertions.assertTrue(manager.reserveRunSlot(candidate.getId()));
        Assertions.assertTrue(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        manager.acquireAssistantSlot(UUID.randomUUID());
        manager.acquireTransientSlot();

        var pool = mapper.valueToTree(manager.snapshot()).path("pool");
        Assertions.assertEquals(4, pool.path("occupied").asInt(-1));
        Assertions.assertEquals(1, pool.path("runSlots").asInt(-1));
        Assertions.assertEquals(1, pool.path("assistantSlots").asInt(-1));
        Assertions.assertEquals(2, pool.path("assistantLimit").asInt(-1));
        Assertions.assertEquals(2, pool.path("benchmarkSlots").asInt(-1));
        Assertions.assertEquals(2, pool.path("benchmarkLimit").asInt(-1));
        Assertions.assertEquals(1, pool.path("modelProbeSlots").asInt(-1));
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void failedSpawnWritesStderrDumpBeforeRethrowing() throws Exception {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ApplicationEventPublisher eventPublisher = Mockito.mock(ApplicationEventPublisher.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                new WorkerRunProcessStateService(runRepository),
                new ObjectMapper(),
                eventPublisher,
                new AcpProcessLauncher(settingsService, new ObjectMapper()),
                java.time.Duration.ofMillis(300)
        );
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).build();
        Mockito.lenient().when(settingsService.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(64, 2, 1));
        Mockito.when(settingsService.getRuntimeAgentLaunchCommand("claude"))
                .thenReturn("echo agent-crashed 1>&2; sleep 1");
        Mockito.when(runWorkspacePaths.resolveRunRoot(run.getWorkspaceRoot(), run.getId())).thenReturn(tempDir);
        Path stderrDump = tempDir.resolve("agent.stderr.log");

        AcpRuntimeException ex = Assertions.assertThrows(
                AcpRuntimeException.class,
                () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "claude", stderrDump)
        );

        Assertions.assertEquals("ACP_PROCESS_TERMINATED", ex.getErrorCode());
        Assertions.assertTrue(java.nio.file.Files.readString(stderrDump).contains("agent-crashed"));
    }

    @Test
    @org.junit.jupiter.api.Timeout(25)
    void stoppingAnotherRunDoesNotWaitForAnInitializingAgent() throws Exception {
        var settings = Mockito.mock(AcpProcessSettings.class);
        var workspaces = Mockito.mock(RunWorkspacePaths.class);
        var runs = Mockito.mock(ExecutionRunRepository.class);
        var mapper = new ObjectMapper();
        var running = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING).build();
        var initializing = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING).build();
        var runningRoot = tempDir.resolve("running");
        var initializingRoot = tempDir.resolve("initializing");
        var readyPeer = runningRoot.resolve("peer");
        var blockedPeer = initializingRoot.resolve("peer");
        Mockito.when(settings.getAcpCapacityLimits())
                .thenReturn(new ru.hgd.sdlc.application.settings.AcpCapacityLimits(2, 1, 1));
        Mockito.when(settings.getRuntimeAgentLaunchCommand("running-peer"))
                .thenReturn(AcpShellFixture.command(readyPeer, "normal"));
        Mockito.when(settings.getRuntimeAgentLaunchCommand("blocked-peer"))
                .thenReturn(AcpShellFixture.command(blockedPeer, "initialize-held"));
        Mockito.when(workspaces.resolveRunRoot(running.getWorkspaceRoot(), running.getId())).thenReturn(runningRoot);
        Mockito.when(workspaces.resolveRunRoot(initializing.getWorkspaceRoot(), initializing.getId())).thenReturn(initializingRoot);
        var manager = new AcpProcessManager(settings, workspaces, new WorkerRunProcessStateService(runs), mapper,
                Mockito.mock(ApplicationEventPublisher.class), new AcpProcessLauncher(settings, mapper),
                Duration.ofMillis(300));
        var release = blockedPeer.resolve("release-initialize");
        try (var pool = Executors.newFixedThreadPool(3)) {
            try {
                var ready = manager.ensureRunProcess(AcpRuntimeSnapshots.run(running), "running-peer");
                var startup = pool.submit(() -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(initializing), "blocked-peer"));
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4)).until(() -> {
                    var requests = blockedPeer.resolve("requests.jsonl");
                    return Files.exists(requests) && Files.readString(requests).contains("initialize");
                });
                var sameRun = pool.submit(() -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(initializing), "blocked-peer"));

                var stop = pool.submit(() -> manager.stop(running.getId(), "test Stop"));
                stop.get(3, TimeUnit.SECONDS);
                Assertions.assertFalse(ready.process().isAlive());
                Assertions.assertFalse(startup.isDone());
                Assertions.assertFalse(sameRun.isDone());
                Assertions.assertEquals(1, manager.liveCount());

                Files.createFile(release);
                var newProcess = startup.get(4, TimeUnit.SECONDS);
                Assertions.assertSame(newProcess, sameRun.get(4, TimeUnit.SECONDS));
                Assertions.assertTrue(newProcess.process().isAlive());
            } finally {
                if (Files.notExists(release)) {
                    Files.createFile(release);
                }
            }
        } finally {
            manager.stop(running.getId(), "test finished");
            manager.stop(initializing.getId(), "test finished");
            AcpShellFixture.cleanup(readyPeer);
            AcpShellFixture.cleanup(blockedPeer);
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void slowInitializeKeepsTheProcessBirthTimeFromTheOsInTheRunAndMarker() throws Exception {
        var settings = Mockito.mock(AcpProcessSettings.class);
        var workspace = Mockito.mock(RunWorkspacePaths.class);
        var runs = Mockito.mock(ExecutionRunRepository.class);
        var mapper = new ObjectMapper();
        var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING).build();
        var fixture = tempDir.resolve("fixture-slow");
        Mockito.when(settings.getAcpCapacityLimits())
                .thenReturn(new ru.hgd.sdlc.application.settings.AcpCapacityLimits(5, 2, 1));
        Mockito.when(settings.getRuntimeAgentLaunchCommand("claude"))
                .thenReturn(AcpShellFixture.command(fixture, "initialize-slow"));
        Mockito.when(workspace.resolveRunRoot(run.getWorkspaceRoot(), run.getId())).thenReturn(tempDir);
        Mockito.when(runs.findById(run.getId())).thenReturn(java.util.Optional.of(run));
        var manager = new AcpProcessManager(settings, workspace, new WorkerRunProcessStateService(runs), mapper,
                Mockito.mock(ApplicationEventPublisher.class), new AcpProcessLauncher(settings, mapper),
                java.time.Duration.ofMillis(300));
        try {
            // Wall-clock adjustments can skew the OS birth time relative to Instant.now().
            long beforeLaunch = System.nanoTime();
            var active = manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "claude");
            Assertions.assertTrue(System.nanoTime() - beforeLaunch >= TimeUnit.SECONDS.toNanos(5));
            var actualBirth = active.process().info().startInstant().orElseThrow();
            Assertions.assertNotEquals(actualBirth, active.lastSeenAt());
            Assertions.assertEquals(actualBirth, active.startedAt());
            Assertions.assertEquals(actualBirth, run.getAcpProcessStartedAt());
            var marker = mapper.readTree(tempDir.resolve(".hgsdlc/acp/process.json").toFile());
            Assertions.assertEquals(actualBirth, Instant.parse(marker.path("started_at").asText()));
        } finally {
            manager.stop(run.getId(), "test finished");
            AcpShellFixture.cleanup(fixture);
        }
    }

    @Test
    void claudeReusesOnlyTheProcessBoundToTheRequestedGatewayModel() throws Exception {
        var settings = Mockito.mock(AcpProcessSettings.class);
        var workspace = Mockito.mock(RunWorkspacePaths.class);
        var runs = Mockito.mock(ExecutionRunRepository.class);
        var mapper = new ObjectMapper();
        var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING).build();
        var fixture = tempDir.resolve("fixture-claude");
        var root = Files.createDirectory(tempDir.resolve("run"));
        Files.writeString(tempDir.resolve("key"), "fixture-chosen");
        var file = Files.writeString(tempDir.resolve("profile.yaml"), """
                claude:
                  connection: {baseUrl: https://example.org, apiKeyFile: key, defaultModel: fixture-model}
                """);
        var profile = AgentProfileLoader.load(file.toString(), "profile", true);
        var gateway = FixtureGateway.client();
        var launcher = new AcpProcessLauncher(settings, mapper,
                (WorkerRunProcesses) null, profile, gateway);
        var peer = AcpShellFixture.command(fixture, "normal");
        var script = fixture.resolve("agent.sh");
        Files.writeString(script, Files.readString(script)
                .replace("fixture-model", "$ANTHROPIC_MODEL")
                .replace("\"availableModels\":[", "\"availableModels\":[{\"modelId\":\"opus\"},")
                .replace("\"$ANTHROPIC_MODEL\"", "\"'\"$ANTHROPIC_MODEL\"'\""));
        Mockito.when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(5, 2, 1));
        Mockito.when(settings.getRuntimeAgentLaunchCommand("claude")).thenReturn(peer);
        Mockito.when(workspace.resolveRunRoot(run.getWorkspaceRoot(), run.getId())).thenReturn(root);
        Mockito.when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        var manager = new AcpProcessManager(settings, workspace, new WorkerRunProcessStateService(runs), mapper,
                Mockito.mock(ApplicationEventPublisher.class), launcher, Duration.ofMillis(300));
        var request = AcpRuntimeSnapshots.run(run);
        try {
            var first = manager.ensureRunProcess(request, "claude", null, List.of(), "claude-test-a");
            Assertions.assertSame(first, manager.ensureRunProcess(request, "claude", null, List.of(), "claude-test-a"));
            var second = manager.ensureRunProcess(request, "claude", null, List.of(), "claude-test-b");
            Assertions.assertFalse(first.process().isAlive());
            var models = second.connection().newSession(root, Duration.ofSeconds(5)).models();
            Assertions.assertEquals("claude-test-b", models.currentModelId());
            Assertions.assertEquals(List.of("claude-test-b"),
                    models.availableModels().stream().map(AcpClientSideConnection.ModelInfo::modelId).toList());
            Mockito.verify(gateway, Mockito.times(1)).load(Mockito.eq("claude"), Mockito.any());
        } finally {
            manager.stop(run.getId(), "test finished");
            AcpShellFixture.cleanup(fixture);
        }
    }

    @Test
    void reusesUnchangedRuntimeSettingsAndRestartsBetweenTurnsOnChanges() throws Exception {
        var settings = Mockito.mock(AcpProcessSettings.class);
        var workspace = Mockito.mock(RunWorkspacePaths.class);
        var runs = Mockito.mock(ExecutionRunRepository.class);
        var mapper = new ObjectMapper();
        var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING).build();
        var fixture = tempDir.resolve("fixture-settings");
        Mockito.when(settings.getAcpCapacityLimits())
                .thenReturn(new ru.hgd.sdlc.application.settings.AcpCapacityLimits(5, 2, 1));
        Mockito.when(settings.getRuntimeAgentLaunchCommand("claude")).thenReturn(AcpShellFixture.command(fixture, "normal"));
        Mockito.when(workspace.resolveRunRoot(run.getWorkspaceRoot(), run.getId())).thenReturn(tempDir);
        Mockito.when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        var manager = new AcpProcessManager(settings, workspace, new WorkerRunProcessStateService(runs), mapper);
        Path dir = Files.createDirectory(tempDir.resolve(".claude"));
        Path file = Files.writeString(dir.resolve("settings.json"), "{\"language\":\"German\"}");
        var request = AcpRuntimeSnapshots.run(run);
        try {
            var first = manager.ensureRunProcess(request, "claude");
            Files.writeString(dir.resolve("settings.local.json"), "{\"language\":\"French\"}");
            Files.writeString(file, Files.readString(file));
            Assertions.assertSame(first, manager.ensureRunProcess(request, "claude"));
            Files.writeString(file, "{\"language\":\"Dutch\"}");
            var second = manager.ensureRunProcess(request, "claude");
            Assertions.assertNotSame(first, second);
            Assertions.assertFalse(first.process().isAlive());
            Files.delete(file);
            Assertions.assertNotSame(second, manager.ensureRunProcess(request, "claude"));
        } finally {
            manager.stop(run.getId(), "test finished");
            AcpShellFixture.cleanup(fixture);
        }
    }

    @Test
    void ensureRunProcessRejectsStaleSnapshotOfCancelledRun() {
        var settings = Mockito.mock(AcpProcessSettings.class);
        var runRepository = Mockito.mock(ExecutionRunRepository.class);
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        var manager = new AcpProcessManager(
                settings, Mockito.mock(RunWorkspacePaths.class), new WorkerRunProcessStateService(runRepository), new ObjectMapper(),
                Mockito.mock(ApplicationEventPublisher.class), launcher, java.time.Duration.ofMillis(300));
        UUID runId = UUID.randomUUID();
        RunEntity running = RunEntity.builder().id(runId).status(RunStatus.RUNNING).build();
        RunEntity cancelled = RunEntity.builder().id(runId).status(RunStatus.CANCELLED).build();
        Mockito.when(runRepository.findById(runId)).thenReturn(java.util.Optional.of(cancelled));

        AcpRuntimeException error = Assertions.assertThrows(
                AcpRuntimeException.class, () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(running), "claude"));

        Assertions.assertEquals("RUN_CANCELLED", error.getErrorCode());
        Mockito.verifyNoInteractions(launcher);
    }

    @Test
    void transientModelProbeUsesSharedCapacityAndPublishesRelease() {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ApplicationEventPublisher eventPublisher = Mockito.mock(ApplicationEventPublisher.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                new WorkerRunProcessStateService(runRepository),
                new ObjectMapper(),
                eventPublisher,
                new AcpProcessLauncher(settingsService, new ObjectMapper()),
                java.time.Duration.ofMillis(300)
        );
        Mockito.lenient().when(settingsService.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(1, 2, 1));

        UUID slot = manager.acquireTransientSlot();

        Assertions.assertEquals(1, manager.liveCount());
        Assertions.assertThrows(AcpProcessLimitReachedException.class, manager::acquireTransientSlot);

        manager.releaseTransientSlot(slot);

        Assertions.assertEquals(0, manager.liveCount());
        Mockito.verify(eventPublisher).publishEvent(Mockito.any(AcpSlotFreedEvent.class));
    }

    @Test
    void reservedContinuationKeepsItsSlotIfItsIdleProcessExitsBeforeResume() throws Exception {
        var settings = Mockito.mock(AcpProcessSettings.class);
        var runs = Mockito.mock(ExecutionRunRepository.class);
        var manager = new AcpProcessManager(settings, Mockito.mock(RunWorkspacePaths.class), new WorkerRunProcessStateService(runs), new ObjectMapper(),
                Mockito.mock(ApplicationEventPublisher.class), Mockito.mock(AcpProcessLauncher.class),
                java.time.Duration.ofMillis(300));
        Mockito.when(settings.getAcpCapacityLimits())
                .thenReturn(new ru.hgd.sdlc.application.settings.AcpCapacityLimits(1, 1, 1));
        var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.QUEUED).build();
        Mockito.when(runs.findById(run.getId())).thenReturn(java.util.Optional.of(run));
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(true);
        putProcess(manager, new AcpRunProcess(run.getId(), "codex", "codex-acp", process,
                Mockito.mock(AcpClientSideConnection.class), tempDir, Instant.EPOCH,
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.EPOCH)));

        Assertions.assertTrue(manager.reserveRunSlot(run.getId()));
        Assertions.assertEquals(1, manager.liveCount());

        Mockito.when(process.isAlive()).thenReturn(false);
        Assertions.assertFalse(manager.hasCapacity(UUID.randomUUID()));
        Assertions.assertEquals(1, manager.liveCount());

        manager.releaseRunSlot(run.getId());
        Assertions.assertTrue(manager.hasCapacity(UUID.randomUUID()));
    }

    @Test
    void hasCapacitySuspendsLeastRecentlySeenIdleGateProcessWhenLimitIsReached() throws Exception {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ApplicationEventPublisher eventPublisher = Mockito.mock(ApplicationEventPublisher.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                new WorkerRunProcessStateService(runRepository),
                new ObjectMapper(),
                eventPublisher,
                new AcpProcessLauncher(settingsService, new ObjectMapper()),
                java.time.Duration.ofMillis(300)
        );
        UUID idleGateRunId = UUID.randomUUID();
        Process idleProcess = Mockito.mock(Process.class);
        ProcessHandle parent = Mockito.mock(ProcessHandle.class);
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        stubTrackedProcess(idleProcess, parent, 9001L);
        putProcess(manager, new AcpRunProcess(
                idleGateRunId,
                "qwen",
                "qwen --acp",
                idleProcess,
                connection,
                Path.of("/tmp/run-idle-gate"),
                Instant.parse("2026-07-15T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-15T00:00:01Z"))
        ));
        RunEntity idleGateRun = RunEntity.builder()
                .id(idleGateRunId)
                .status(RunStatus.WAITING_GATE)
                .acpProcessPid(9001L)
                .acpProcessStatus(AcpProcessStatus.IDLE)
                .build();
        Mockito.lenient().when(settingsService.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(1, 2, 1));
        Mockito.when(runRepository.findById(idleGateRunId)).thenReturn(java.util.Optional.of(idleGateRun));

        boolean hasCapacity = manager.hasCapacity(UUID.randomUUID());

        Assertions.assertTrue(hasCapacity);
        Assertions.assertEquals(AcpProcessStatus.SUSPENDED, idleGateRun.getAcpProcessStatus());
        Assertions.assertNull(idleGateRun.getAcpProcessPid());
        Mockito.verify(connection).close();
        Mockito.verify(eventPublisher).publishEvent(Mockito.any(AcpSlotFreedEvent.class));
    }

    @Test
    void ensureRunProcessFailsFastWhenLiveProcessLimitIsReached() throws Exception {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ApplicationEventPublisher eventPublisher = Mockito.mock(ApplicationEventPublisher.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                new WorkerRunProcessStateService(runRepository),
                new ObjectMapper(),
                eventPublisher,
                new AcpProcessLauncher(settingsService, new ObjectMapper()),
                java.time.Duration.ofMillis(300)
        );
        UUID liveRunId = UUID.randomUUID();
        Process liveProcess = Mockito.mock(Process.class);
        Mockito.when(liveProcess.isAlive()).thenReturn(true);
        Mockito.when(liveProcess.pid()).thenReturn(1001L);
        putProcess(manager, new AcpRunProcess(
                liveRunId,
                "qwen",
                "qwen --acp",
                liveProcess,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/run-a"),
                Instant.parse("2026-07-15T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-15T00:00:01Z"))
        ));
        Mockito.lenient().when(settingsService.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(1, 2, 1));
        RunEntity secondRun = RunEntity.builder().id(UUID.randomUUID()).build();

        AcpProcessLimitReachedException ex = Assertions.assertThrows(
                AcpProcessLimitReachedException.class,
                () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(secondRun), "codex")
        );

        Assertions.assertEquals("ACP_PROCESS_LIMIT_REACHED", ex.getErrorCode());
        Assertions.assertEquals(1, ex.getDetails().get("max_live_processes"));
        Assertions.assertEquals(1, ex.getDetails().get("live_processes"));
        Assertions.assertEquals(secondRun.getId().toString(), ex.getDetails().get("run_id"));
        Assertions.assertEquals("codex", ex.getDetails().get("coding_agent"));
        Mockito.verify(settingsService, Mockito.never()).getRuntimeAgentLaunchCommand(Mockito.anyString());
        Mockito.verifyNoInteractions(runWorkspacePaths);
        Mockito.verify(runRepository).findById(liveRunId);
    }

    @Test
    void confirmedStopReleasesSlotEvenWhenDiagnosticWriteFails() throws Exception {
        var settings = Mockito.mock(AcpProcessSettings.class);
        Mockito.when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(1, 0, 0));
        var events = Mockito.mock(ApplicationEventPublisher.class);
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        var runs = Mockito.mock(ExecutionRunRepository.class);
        var manager = new AcpProcessManager(settings, Mockito.mock(RunWorkspacePaths.class),
                new WorkerRunProcessStateService(runs), new ObjectMapper(), events, launcher);
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(true);
        var entry = new AcpRunProcess(runId, "qwen", "qwen --acp", process,
                Mockito.mock(AcpClientSideConnection.class), tempDir, Instant.EPOCH,
                new AcpRunProcess.State(AcpProcessStatus.ACTIVE, Instant.EPOCH));
        putProcess(manager, entry);
        Mockito.when(runs.findById(runId)).thenThrow(new IllegalStateException("database unavailable"));
        Assertions.assertEquals(1, manager.liveCount());

        manager.stop(runId, "before shell");
        manager.stop(runId, "already stopped");

        Assertions.assertEquals(0, manager.liveCount());
        Assertions.assertTrue(manager.snapshot().processes().isEmpty());
        Mockito.verify(launcher).stop(Mockito.any());
        Mockito.verify(events).publishEvent(Mockito.isA(AcpSlotFreedEvent.class));
        UUID nextRunId = UUID.randomUUID();
        Mockito.when(runs.findById(nextRunId)).thenReturn(Optional.of(
                RunEntity.builder().id(nextRunId).status(RunStatus.QUEUED).build()));
        Assertions.assertTrue(manager.reserveRunSlot(nextRunId));
    }

    @Test
    void stopForceKillsDescendantThatSurvivesGracefulTermination() throws Exception {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                new WorkerRunProcessStateService(runRepository),
                new ObjectMapper()
        );
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        ProcessHandle parent = Mockito.mock(ProcessHandle.class);
        ProcessHandle child = Mockito.mock(ProcessHandle.class);
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(process.isAlive()).thenReturn(true);
        Mockito.when(process.pid()).thenReturn(2000L);
        Mockito.when(process.toHandle()).thenReturn(parent);
        Mockito.when(process.descendants()).thenReturn(Stream.of(child));
        Mockito.when(process.waitFor(Mockito.anyLong(), Mockito.eq(TimeUnit.SECONDS))).thenReturn(true);
        Mockito.when(parent.pid()).thenReturn(2000L);
        Mockito.when(parent.descendants()).thenReturn(Stream.of(child));
        Mockito.when(parent.isAlive()).thenReturn(false);
        Mockito.when(child.pid()).thenReturn(2001L);
        java.util.concurrent.atomic.AtomicBoolean childAlive = new java.util.concurrent.atomic.AtomicBoolean(true);
        Mockito.when(child.isAlive()).thenAnswer(ignored -> childAlive.get());
        Mockito.when(child.destroyForcibly()).thenAnswer(ignored -> {
            childAlive.set(false);
            return true;
        });
        putProcess(manager, new AcpRunProcess(
                runId,
                "qwen",
                "qwen --acp",
                process,
                connection,
                Path.of("/tmp/run-a"),
                Instant.EPOCH,
                new AcpRunProcess.State(AcpProcessStatus.ACTIVE, Instant.EPOCH)
        ));

        manager.stop(runId, "test stop");

        Mockito.verify(connection).close();
        Mockito.verify(child).destroy();
        Mockito.verify(child).destroyForcibly();
    }

    @Test
    void unconfirmedStopRetainsSlotAndPreventsWorkspaceReuse() throws Exception {
        var settings = Mockito.mock(AcpProcessSettings.class);
        var repository = Mockito.mock(ExecutionRunRepository.class);
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        var manager = new AcpProcessManager(settings, Mockito.mock(RunWorkspacePaths.class), new WorkerRunProcessStateService(repository),
                new ObjectMapper(), Mockito.mock(ApplicationEventPublisher.class), launcher);
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        var connection = Mockito.mock(AcpClientSideConnection.class);
        var tracked = new AcpRunProcess(runId, "qwen", "qwen --acp", process, connection,
                Path.of("/tmp/run-stop-failed"), Instant.EPOCH,
                new AcpRunProcess.State(AcpProcessStatus.ACTIVE, Instant.EPOCH));
        putProcess(manager, tracked);
        var error = AcpCompletionBarrier.error("STOP_UNCONFIRMED", "child still alive");
        Mockito.doThrow(error).when(launcher).stop(Mockito.any());
        org.junit.jupiter.api.Assertions.assertThrows(ru.hgd.sdlc.application.execution.exception.AcpRuntimeException.class,
                () -> manager.stop(runId, "completion failed"));
        org.junit.jupiter.api.Assertions.assertEquals(1, manager.liveCount());
        RunEntity run = new RunEntity();
        run.setId(runId);
        org.junit.jupiter.api.Assertions.assertSame(error,
                org.junit.jupiter.api.Assertions.assertThrows(ru.hgd.sdlc.application.execution.exception.AcpRuntimeException.class,
                        () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen")));
        Mockito.verify(launcher, Mockito.never()).startRun(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(Path.class));
    }

    @Test
    void failedManagedInitializeKeepsCapacityUntilASecondStopConfirmsExit() {
        var settings = Mockito.mock(AcpProcessSettings.class);
        Mockito.when(settings.getAcpCapacityLimits())
                .thenReturn(new ru.hgd.sdlc.application.settings.AcpCapacityLimits(3, 1, 1));
        var runs = Mockito.mock(ExecutionRunRepository.class);
        var workspaces = Mockito.mock(RunWorkspacePaths.class);
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        var manager = new AcpProcessManager(settings, workspaces, new WorkerRunProcessStateService(runs), new ObjectMapper(),
                Mockito.mock(ApplicationEventPublisher.class), launcher);
        var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING).build();
        var process = Mockito.mock(Process.class);
        var connection = Mockito.mock(AcpClientSideConnection.class);
        var started = new AcpProcessLauncher.StartedAcpProcess("fixture", process, connection);
        var unconfirmed = new AcpProcessLauncher.ManagedStopUnconfirmed(started,
                new ru.hgd.sdlc.application.execution.exception.AcpRuntimeException(
                        "ACP_COMPLETION_STOP_UNCONFIRMED", "missing exit proof"));
        Mockito.when(workspaces.resolveRunRoot(run.getWorkspaceRoot(), run.getId())).thenReturn(tempDir);
        Mockito.when(launcher.startRun(
                Mockito.eq("qwen"), Mockito.eq(tempDir), Mockito.eq(run.getId()),
                Mockito.nullable(Path.class))).thenThrow(unconfirmed);
        Mockito.when(launcher.hasManagedGroup(process)).thenReturn(true);

        Assertions.assertSame(unconfirmed, Assertions.assertThrows(
                AcpProcessLauncher.ManagedStopUnconfirmed.class, () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen")));
        Assertions.assertEquals(1, manager.liveCount());
        Assertions.assertSame(unconfirmed, Assertions.assertThrows(
                AcpProcessLauncher.ManagedStopUnconfirmed.class, () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen")));

        manager.stop(run.getId(), "retry");
        Mockito.verify(launcher).stop(started);
        Assertions.assertEquals(0, manager.liveCount());
    }

    @Test
    void shutdownStopsIdleAndActiveTrackedProcesses() throws Exception {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ApplicationEventPublisher eventPublisher = Mockito.mock(ApplicationEventPublisher.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                new WorkerRunProcessStateService(runRepository),
                new ObjectMapper(),
                eventPublisher,
                new AcpProcessLauncher(settingsService, new ObjectMapper()),
                java.time.Duration.ofMillis(300)
        );
        UUID idleRunId = UUID.randomUUID();
        UUID activeRunId = UUID.randomUUID();
        Process idleProcess = Mockito.mock(Process.class);
        Process activeProcess = Mockito.mock(Process.class);
        ProcessHandle idleParent = Mockito.mock(ProcessHandle.class);
        ProcessHandle activeParent = Mockito.mock(ProcessHandle.class);
        AcpClientSideConnection idleConnection = Mockito.mock(AcpClientSideConnection.class);
        AcpClientSideConnection activeConnection = Mockito.mock(AcpClientSideConnection.class);
        stubTrackedProcess(idleProcess, idleParent, 3001L);
        stubTrackedProcess(activeProcess, activeParent, 3002L);
        putProcess(manager, new AcpRunProcess(
                idleRunId,
                "qwen",
                "qwen --acp",
                idleProcess,
                idleConnection,
                Path.of("/tmp/run-idle"),
                Instant.EPOCH,
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.EPOCH)
        ));
        putProcess(manager, new AcpRunProcess(
                activeRunId,
                "codex",
                "codex --acp",
                activeProcess,
                activeConnection,
                Path.of("/tmp/run-active"),
                Instant.EPOCH,
                new AcpRunProcess.State(AcpProcessStatus.ACTIVE, Instant.EPOCH)
        ));
        RunEntity idleRun = RunEntity.builder()
                .id(idleRunId)
                .status(RunStatus.WAITING_GATE)
                .acpProcessPid(3001L)
                .acpProcessStatus(AcpProcessStatus.IDLE)
                .build();
        RunEntity activeRun = RunEntity.builder()
                .id(activeRunId)
                .status(RunStatus.RUNNING)
                .acpProcessPid(3002L)
                .acpProcessStatus(AcpProcessStatus.ACTIVE)
                .build();
        Mockito.when(runRepository.findById(idleRunId)).thenReturn(java.util.Optional.of(idleRun));
        Mockito.when(runRepository.findById(activeRunId)).thenReturn(java.util.Optional.of(activeRun));

        manager.shutdown();

        Mockito.verify(idleConnection).close();
        Mockito.verify(activeConnection).close();
        Mockito.verify(idleParent).destroy();
        Mockito.verify(activeParent).destroy();
        Assertions.assertEquals(AcpProcessStatus.STOPPED, idleRun.getAcpProcessStatus());
        Assertions.assertEquals(AcpProcessStatus.STOPPED, activeRun.getAcpProcessStatus());
        Assertions.assertNull(idleRun.getAcpProcessPid());
        Assertions.assertNull(activeRun.getAcpProcessPid());
        Mockito.verify(runRepository).save(idleRun);
        Mockito.verify(runRepository).save(activeRun);
        Mockito.verify(eventPublisher, Mockito.never()).publishEvent(Mockito.any(AcpSlotFreedEvent.class));
    }

    @Test
    void ownedOrphanCleanupDoesNotTreatRecordedPidAsProofOfTermination() {
        var runs = Mockito.mock(ExecutionRunRepository.class);
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.managedWorker()).thenReturn(
                new ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity("worker", UUID.randomUUID()));
        var manager = new AcpProcessManager(Mockito.mock(AcpProcessSettings.class), Mockito.mock(RunWorkspacePaths.class),
                new WorkerRunProcessStateService(runs), new ObjectMapper(), Mockito.mock(ApplicationEventPublisher.class), launcher);
        var runId = UUID.randomUUID();

        var result = manager.cleanupOrphan(runId, Long.MAX_VALUE, Instant.EPOCH, "diagnostic",
                AcpProcessStatus.STOPPED);

        org.junit.jupiter.api.Assertions.assertEquals(AcpProcessLifecyclePort.CleanupResult.SKIPPED, result);
        Mockito.verifyNoInteractions(runs);
    }

    @Test
    void cleanupOrphanForceKillsRecordedProcessTree() throws Exception {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                new WorkerRunProcessStateService(runRepository),
                new ObjectMapper()
        );
        Process orphan = new ProcessBuilder(ProcessShells.bashCommand(
                "trap '' TERM; bash -lc \"trap '' TERM; sleep 30\" & wait"
        )).start();
        List<Long> descendantPids = List.of();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.WAITING_GATE)
                .acpProcessPid(orphan.pid())
                .acpProcessStatus(AcpProcessStatus.ACTIVE)
                .build();
        Mockito.when(runRepository.findById(runId)).thenReturn(java.util.Optional.of(run));
        try {
            descendantPids = waitForDescendantPids(orphan);
            Instant recordedStartedAt = orphan.info().startInstant().orElse(Instant.now());
            String recordedCommand = orphan.info()
                    .commandLine()
                    .orElse(orphan.info().command().orElse(ProcessShells.bashExecutable()));

            AcpProcessLifecyclePort.CleanupResult result = manager.cleanupOrphan(
                    runId,
                    orphan.pid(),
                    recordedStartedAt,
                    recordedCommand,
                    AcpProcessStatus.SUSPENDED
            );

            Assertions.assertEquals(AcpProcessLifecyclePort.CleanupResult.CLEANED, result);
            Assertions.assertTrue(orphan.waitFor(2, TimeUnit.SECONDS));
            Assertions.assertFalse(ProcessHandle.of(orphan.pid()).map(ProcessHandle::isAlive).orElse(false));
            for (Long descendantPid : descendantPids) {
                // SIGKILL асинхронен: descendant может умереть на мгновение позже
                // родителя. cleanupOrphan возвращается сразу после destroyForcibly,
                // поэтому ждём выхода с таймаутом — иначе мгновенная isAlive-проверка
                // флакает на нагруженном CI.
                ProcessHandle.of(descendantPid).ifPresent(handle -> {
                    try {
                        handle.onExit().get(15, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (java.util.concurrent.ExecutionException
                            | java.util.concurrent.TimeoutException e) {
                        // провал ожидания уронит ассерт ниже с честной диагностикой
                    }
                });
                Assertions.assertFalse(ProcessHandle.of(descendantPid).map(ProcessHandle::isAlive).orElse(false));
            }
            Assertions.assertEquals(AcpProcessStatus.SUSPENDED, run.getAcpProcessStatus());
            Assertions.assertNull(run.getAcpProcessPid());
            Mockito.verify(runRepository).save(run);
        } finally {
            for (Long descendantPid : descendantPids) {
                ProcessHandle.of(descendantPid).ifPresent(ProcessHandle::destroyForcibly);
            }
            orphan.descendants().forEach(ProcessHandle::destroyForcibly);
            orphan.destroyForcibly();
        }
    }

    @Test
    void cleanupOrphanSkipsLivePidWhenRecordedIdentityDoesNotMatch() throws Exception {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                new WorkerRunProcessStateService(runRepository),
                new ObjectMapper()
        );
        ProcessBuilder orphanBuilder = new ProcessBuilder(ProcessShells.bashCommand("sleep 30"));
        ProcessShells.configureBashEnvironment(orphanBuilder);
        Process orphan = orphanBuilder.start();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.WAITING_GATE)
                .acpProcessPid(orphan.pid())
                .acpProcessStatus(AcpProcessStatus.ACTIVE)
                .build();
        Mockito.when(runRepository.findById(runId)).thenReturn(java.util.Optional.of(run));
        try {
            AcpProcessLifecyclePort.CleanupResult result = manager.cleanupOrphan(
                    runId,
                    orphan.pid(),
                    Instant.EPOCH,
                    "definitely-not-the-recorded-command",
                    AcpProcessStatus.SUSPENDED
            );

            Assertions.assertEquals(AcpProcessLifecyclePort.CleanupResult.SKIPPED, result);
            Assertions.assertTrue(ProcessHandle.of(orphan.pid()).map(ProcessHandle::isAlive).orElse(false));
            Assertions.assertEquals(AcpProcessStatus.ACTIVE, run.getAcpProcessStatus());
            Assertions.assertEquals(orphan.pid(), run.getAcpProcessPid());
            Mockito.verify(runRepository, Mockito.never()).save(run);
        } finally {
            orphan.destroyForcibly();
        }
    }

    @Test
    void cleanupOrphanClearsStaleMetadataWhenPidDoesNotExist() {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                new WorkerRunProcessStateService(runRepository),
                new ObjectMapper()
        );
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.WAITING_GATE)
                .acpProcessPid(Long.MAX_VALUE)
                .acpProcessStatus(AcpProcessStatus.ACTIVE)
                .build();
        Mockito.when(runRepository.findById(runId)).thenReturn(java.util.Optional.of(run));

        AcpProcessLifecyclePort.CleanupResult result = manager.cleanupOrphan(
                runId,
                Long.MAX_VALUE,
                Instant.parse("2026-07-16T00:00:00Z"),
                "qwen --acp",
                AcpProcessStatus.SUSPENDED
        );

        Assertions.assertEquals(AcpProcessLifecyclePort.CleanupResult.CLEANED, result);
        Assertions.assertEquals(AcpProcessStatus.SUSPENDED, run.getAcpProcessStatus());
        Assertions.assertNull(run.getAcpProcessPid());
        Mockito.verify(runRepository).save(run);
    }

    private List<Long> waitForDescendantPids(Process process) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            List<Long> descendants = process.descendants()
                    .map(ProcessHandle::pid)
                    .toList();
            if (!descendants.isEmpty()) {
                return descendants;
            }
            Thread.sleep(25);
        }
        Assertions.fail("Timed out waiting for orphan descendant process");
        return List.of();
    }

    private void stubTrackedProcess(Process process, ProcessHandle parent, long pid) {
        Mockito.when(process.isAlive()).thenReturn(true);
        Mockito.when(process.pid()).thenReturn(pid);
        Mockito.when(process.toHandle()).thenReturn(parent);
        Mockito.when(parent.pid()).thenReturn(pid);
        Mockito.when(parent.descendants()).thenReturn(Stream.empty());
        Mockito.when(parent.isAlive()).thenReturn(true, false);
    }

    @SuppressWarnings("unchecked")
    private void putProcess(AcpProcessManager manager, AcpRunProcess process) throws Exception {
        Field field = AcpProcessManager.class.getDeclaredField("processes");
        field.setAccessible(true);
        ConcurrentHashMap<UUID, AcpRunProcess> processes =
                (ConcurrentHashMap<UUID, AcpRunProcess>) field.get(manager);
        processes.put(process.runId(), process);
    }
}
