package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.WorkerRunProcessState;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Recovery;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryConfirmation;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry.RunStoppingException;
import ru.hgd.sdlc.application.execution.support.BenchmarkJudgeAcpTurn;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkerRunStartAdmissionTest {
    @TempDir
    Path volume;

    @Test
    void firstAdmissionRecordsTheActiveGeneration() throws Exception {
        UUID volumeId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var fence = new PreviousWriterFence(lease.launchDirectory().resolveSibling("generations"),
                    volumeId, worker.workerId(), new ObjectMapper());
            var processes = new WorkerRunProcesses(lease, volumeId, worker,
                    mock(ManagedProcessController.class), fence, null);
            assertFalse(processes.previousWritersGone());
            assertTrue(processes.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            assertTrue(processes.previousWritersGone());
            assertEquals(Set.of(worker.incarnationId()), fence.unresolvedGenerations());
        }
    }

    @Test
    void ticketOnlyPredecessorRemainsRecordedIfRetirementIsInterrupted() throws Exception {
        UUID volumeId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        UUID previous = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            UUID binding = lease.bindWorkspace(null, false);
            var ticket = new LaunchTicket(volumeId, worker.workerId(), previous, UUID.randomUUID(),
                    UUID.randomUUID(), volume, null, null);
            var controller = mock(ManagedProcessController.class);
            when(controller.readLaunches()).thenReturn(List.of(ticket), List.of());
            var fence = new PreviousWriterFence(lease.launchDirectory().resolveSibling("generations"),
                    volumeId, worker.workerId(), new ObjectMapper());
            var registry = mock(WorkerRegistryRepository.class);
            var confirmation = new RecoveryConfirmation(previous, volumeId, binding, worker.incarnationId(),
                    "Verified stopped container", "operator", "Operator", Instant.now());
            when(registry.findRecovery(worker, Duration.ZERO))
                    .thenReturn(Optional.of(new Recovery(null, List.of(confirmation), false)));
            doThrow(new IOException("Retirement interrupted after deleting the ticket")).doNothing()
                    .when(controller).retireFencedLaunches(Set.of(previous));

            var first = new WorkerRunProcesses(lease, volumeId, worker, controller, fence, null, registry);
            assertThrows(IOException.class, () -> first.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            assertEquals(Set.of(previous), fence.unresolvedGenerations());
            var replacement = new Identity(worker.workerId(), UUID.randomUUID());
            var restarted = new WorkerRunProcesses(lease, volumeId, replacement, controller, fence, null, registry);
            assertFalse(restarted.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            when(registry.findRecovery(replacement, Duration.ZERO))
                    .thenReturn(Optional.of(new Recovery(null, List.of(confirmation), false)));
            assertTrue(restarted.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            assertEquals(Set.of(replacement.incarnationId()), fence.unresolvedGenerations());
        }
    }

    @Test
    void retriesCurrentGenerationPublicationAfterDirectorySyncFailure() throws Exception {
        UUID volumeId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var controller = mock(ManagedProcessController.class);
            var fence = mock(PreviousWriterFence.class);
            when(fence.unresolvedGenerations()).thenReturn(Set.of(), Set.of(worker.incarnationId()));
            when(fence.unresolvedGenerations(Set.of())).thenReturn(Set.of());
            doThrow(new IOException("Directory sync failed after rename")).doNothing()
                    .when(fence).recordActive(worker.incarnationId());
            var processes = new WorkerRunProcesses(lease, volumeId, worker, controller, fence, null);

            assertThrows(IOException.class, () -> processes.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            assertFalse(processes.previousWritersGone());
            assertTrue(processes.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            assertTrue(processes.previousWritersGone());
        }
    }

    @Test
    void stopDeadlineForJavaWriterQuarantinesEntireWorker() throws Exception {
        UUID volumeId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var controller = mock(ManagedProcessController.class);
            var recycle = new WorkerRecycle(Duration.ofMillis(100), status -> {});
            var processes = new WorkerRunProcesses(lease, volumeId, worker, controller, null, recycle);
            try (var writer = processes.activities().enterWriter(runId)) {
                assertFalse(processes.stopRun(runId, Duration.ofMillis(25)));
                assertTrue(processes.isQuarantined());
                assertThrows(RunStoppingException.class, () -> processes.activities().enterWriter(UUID.randomUUID()));
            }
        }
    }

    @Test
    void stopClosesStartPermissionWhileHelperIsPreparing() throws Exception {
        UUID volumeId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId());
             var executor = Executors.newSingleThreadExecutor()) {
            var store = new LaunchTicketStore(lease.launchDirectory(), volumeId, worker.workerId(), new ObjectMapper());
            var helperReady = new CountDownLatch(1);
            var reachStart = new CountDownLatch(1);
            var platform = new ManagedProcessController.PlatformProcessGroups() {
                @Override
                public Process spawn(LaunchTicket ticket, ProcessExecutionRequest request) {
                    helperReady.countDown();
                    throw new AssertionError("Platform launch must get a START permission callback");
                }

                @Override
                public Process spawn(LaunchTicket ticket, ProcessExecutionRequest request, BooleanSupplier allowStart)
                        throws IOException {
                    assertEquals(List.of(ticket), store.readAll());
                    helperReady.countDown();
                    try {
                        assertTrue(reachStart.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException(interrupted);
                    }
                    assertFalse(allowStart.getAsBoolean());
                    throw new ProcessCancelledException("Stop won before START");
                }

                @Override
                public ExitEvidence stopAndConfirm(LaunchTicket ticket, Duration timeout) {
                    return new ExitEvidence(true, "");
                }
            };
            var processes = new WorkerRunProcesses(lease, volumeId, worker, new ManagedProcessController(store, platform));
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            var launch = executor.submit(() -> {
                try (var task = processes.beginTask(Duration.ofSeconds(3))) {
                    return processes.spawn(new ProcessExecutionRequest(runId,
                            List.of("/bin/true"), volume, 10, null, null, true));
                }
            });
            try {
                assertTrue(helperReady.await(5, TimeUnit.SECONDS));
                processes.activities().requestStop(runId);
            } finally {
                reachStart.countDown();
            }
            var failure = assertThrows(ExecutionException.class, () -> launch.get(5, TimeUnit.SECONDS));
            assertInstanceOf(ProcessCancelledException.class, failure.getCause());
            assertTrue(processes.stopRun(runId, Duration.ofSeconds(3)));
            assertTrue(store.readAll().isEmpty());
        }
    }

    @Test
    void ambiguousStartCannotBeReusedUntilExactTicketConfirmsExit() throws Exception {
        UUID volumeId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var store = new LaunchTicketStore(lease.launchDirectory(), volumeId, worker.workerId(), new ObjectMapper());
            var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
            var helper = mock(Process.class);
            var other = mock(Process.class);
            var retry = mock(Process.class);
            when(platform.spawn(any(), any(), any()))
                    .thenThrow(new StartUnconfirmedException(helper, new IOException("STARTED was lost")))
                    .thenReturn(other, retry);
            when(platform.stopAndConfirm(any(), any())).thenReturn(new ExitEvidence(false, "exit missing"),
                    ExitEvidence.treeReaped());
            var processes = new WorkerRunProcesses(lease, volumeId, worker, new ManagedProcessController(store, platform));
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            var request = new ProcessExecutionRequest(UUID.randomUUID(), List.of("/bin/true"), volume, 10, null, null, true);

            var failure = assertThrows(StartUnconfirmedException.class, () -> processes.spawn(request));
            assertEquals(helper, failure.process());
            assertTrue(processes.manages(helper));
            assertEquals(1, store.readAll().size());
            assertThrows(IOException.class, () -> processes.stopAndConfirm(helper, Duration.ofSeconds(1)));
            assertThrows(IOException.class, () -> processes.spawn(request));
            assertThrows(RunStoppingException.class, () -> processes.activities().enterWriter(request.runId()));
            var sibling = new ProcessExecutionRequest(UUID.randomUUID(), request.command(), volume, 10, null, null, true);
            assertEquals(other, processes.spawn(sibling));

            processes.stopAndConfirm(helper, Duration.ofSeconds(1));
            assertTrue(store.readAll().stream().noneMatch(ticket -> ticket.runId().equals(request.runId())));
            try (var writer = processes.activities().enterWriter(request.runId())) {
                assertEquals(retry, processes.spawn(request));
            }
        }
    }

    @Test
    void stopSignalsEveryTicketBeforeWaitingForUnconfirmedEvidence() throws Exception {
        UUID volumeId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var store = new LaunchTicketStore(lease.launchDirectory(), volumeId, worker.workerId(), new ObjectMapper());
            var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
            when(platform.spawn(any(), any(), any())).thenReturn(mock(Process.class), mock(Process.class));
            var processes = new WorkerRunProcesses(lease, volumeId, worker, new ManagedProcessController(store, platform));
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            var request = new ProcessExecutionRequest(runId, List.of("/bin/true"), volume, 10, null, null, true);
            processes.spawn(request);
            processes.spawn(request);
            var signalled = new HashSet<LaunchTicket>();
            doAnswer(call -> {
                signalled.add(call.getArgument(0));
                return null;
            }).when(platform).requestStop(any());
            var launches = new HashSet<>(store.readAll());
            when(platform.stopAndConfirm(any(), any())).thenAnswer(call -> {
                assertEquals(launches, signalled);
                return new ExitEvidence(false, "exit missing");
            });

            assertEquals(2, launches.size());
            assertFalse(processes.stopRun(runId, Duration.ofSeconds(1)));
            assertEquals(launches, new HashSet<>(store.readAll()));
        }
    }

    @Test
    void taskClosesOnlyItsLaunchesAndReusesAlreadyConfirmedExit() throws Exception {
        UUID volumeId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var store = new LaunchTicketStore(lease.launchDirectory(), volumeId, worker.workerId(), new ObjectMapper());
            var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
            when(platform.spawn(any(), any(), any())).thenReturn(mock(Process.class), mock(Process.class),
                    mock(Process.class));
            when(platform.stopAndConfirm(any(), any())).thenReturn(ExitEvidence.treeReaped());
            var processes = new WorkerRunProcesses(lease, volumeId, worker, new ManagedProcessController(store, platform));
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            var request = new ProcessExecutionRequest(runId, List.of("/bin/true"), volume, 10, null, null, true);
            Process unrelated = processes.spawn(request);
            var unrelatedTicket = store.readAll().getFirst();
            var releases = new java.util.concurrent.atomic.AtomicInteger();
            try (var writer = processes.activities().enterWriter(runId); var task = processes.beginTask(Duration.ofSeconds(1))) {
                var shell = processes.spawn(request);
                var agent = processes.spawn(request);
                processes.afterTaskExit(agent, releases::incrementAndGet);
                processes.stopAndConfirm(shell, Duration.ofSeconds(1));
                assertEquals(2, store.readAll().size());
            }
            assertEquals(List.of(unrelatedTicket), store.readAll());
            assertEquals(1, releases.get());
            org.mockito.Mockito.verify(platform, org.mockito.Mockito.times(2)).stopAndConfirm(any(), any());
            processes.stopAndConfirm(unrelated, Duration.ofSeconds(1));
            assertTrue(store.readAll().isEmpty());
        }
    }

    @Test
    void taskWithUnknownStartRetainsFenceUntilExitConfirmation() throws Exception {
        UUID volumeId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var store = new LaunchTicketStore(lease.launchDirectory(), volumeId, worker.workerId(), new ObjectMapper());
            var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
            var helper = mock(Process.class);
            when(platform.spawn(any(), any(), any()))
                    .thenThrow(new StartUnconfirmedException(helper, new IOException("STARTED missing")));
            when(platform.stopAndConfirm(any(), any())).thenReturn(new ExitEvidence(false, "exit missing"),
                    ExitEvidence.treeReaped());
            var processes = new WorkerRunProcesses(lease, volumeId, worker, new ManagedProcessController(store, platform));
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            var request = new ProcessExecutionRequest(runId, List.of("/bin/true"), volume, 10, null, null, true);
            try (var writer = processes.activities().enterWriter(runId)) {
                var task = processes.beginTask(Duration.ofSeconds(1));
                assertThrows(StartUnconfirmedException.class, () -> processes.spawn(request));
                assertThrows(IllegalStateException.class, task::close);
            }
            assertEquals(1, store.readAll().size());
            assertThrows(RunStoppingException.class, () -> processes.activities().enterWriter(runId));
            processes.stopAndConfirm(helper, Duration.ofSeconds(1));
            assertTrue(store.readAll().isEmpty());
            try (var writer = processes.activities().enterWriter(runId)) {
                assertFalse(processes.activities().hasUnconfirmedProcesses(runId));
            }
        }
    }

    @Test
    void judgeWithOnlyAnUnconfirmedLaunchTicketReleasesCapacityAfterSafeRecovery() throws Exception {
        UUID volumeId = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var mapper = new ObjectMapper();
            var store = new LaunchTicketStore(lease.launchDirectory(), volumeId, worker.workerId(), mapper);
            var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
            var processes = new WorkerRunProcesses(lease, volumeId, worker, new ManagedProcessController(store, platform));
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            var exitConfirmed = new AtomicBoolean();
            when(platform.spawn(any(), any(), any())).thenThrow(new IOException("Launch failed without a Process"));
            when(platform.stopAndConfirm(any(), any())).thenAnswer(call -> {
                if (!exitConfirmed.get()) {
                    return new ExitEvidence(false, "exit missing");
                }
                // Recovery must exclude concurrent cleanup and writers while proving and releasing this ticket.
                try (var competing = processes.activities().tryBeginCleanupWithProcessRecovery(caseId)) {
                    assertNull(competing);
                }
                return ExitEvidence.treeReaped();
            });
            var settings = mock(AcpProcessSettings.class);
            when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn("/bin/true");
            when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(2, 0, 1));
            var workspace = mock(RunWorkspacePaths.class);
            Path judgeRoot = Files.createDirectory(volume.resolve("judge"));
            when(workspace.resolveRunRoot(judgeRoot.toString(), caseId)).thenReturn(judgeRoot);
            var manager = new AcpProcessManager(settings, workspace, mock(WorkerRunProcessState.class), mapper,
                    mock(org.springframework.context.ApplicationEventPublisher.class),
                    new AcpProcessLauncher(settings, mapper, processes));
            var judge = new BenchmarkJudgeAcpTurn(new AcpRuntimeAdapter(manager, settings, mapper));
            var sweeper = new AcpProcessSweeper(manager, () -> 60);
            var request = new BenchmarkJudgeAcpTurn.Request(caseId, 1, "qwen", "fixture-model", "Judge fixture",
                    judgeRoot, judgeRoot.resolve("prompt.txt"), judgeRoot.resolve("stdout.jsonl"),
                    judgeRoot.resolve("stderr.txt"), List.of());

            try (var writer = processes.activities().enterWriter(caseId)) {
                assertTrue(manager.reserveBenchmarkSlot(caseId));
                assertThrows(RunWorkerUnavailableException.class, () -> judge.execute(request));
                assertEquals(List.of(caseId), store.readAll().stream().map(LaunchTicket::runId).toList());
                assertTrue(processes.activities().hasUnconfirmedProcesses(caseId));
                assertTrue(manager.snapshot().processes().isEmpty());
                assertFalse(Files.exists(judgeRoot.resolve(".hgsdlc/acp/process.json")));
                assertThrows(RunWorkerUnavailableException.class, () -> manager.releaseBenchmarkSlot(caseId));
                assertEquals(1, manager.liveCount());
                assertEquals(1, manager.benchmarkLiveCount());
                assertFalse(manager.reserveBenchmarkSlot(UUID.randomUUID()));

                exitConfirmed.set(true);
                sweeper.sweepStaleProcesses();
                verify(platform).stopAndConfirm(any(), any());
                assertEquals(1, store.readAll().size());
                assertEquals(1, manager.benchmarkLiveCount());
            }
            assertThrows(RunStoppingException.class, () -> processes.activities().enterWriter(caseId));
            assertFalse(manager.reserveBenchmarkSlot(caseId));

            sweeper.sweepStaleProcesses();

            verify(platform, times(2)).stopAndConfirm(any(), any());
            assertTrue(store.readAll().isEmpty());
            assertFalse(processes.activities().hasUnconfirmedProcesses(caseId));
            assertEquals(0, manager.liveCount());
            assertEquals(0, manager.benchmarkLiveCount());
            try (var writer = processes.activities().enterWriter(caseId)) {
                assertTrue(manager.reserveBenchmarkSlot(caseId));
                manager.releaseBenchmarkSlot(caseId);
            }
            assertEquals(0, manager.liveCount());
        }
    }

    @Test
    void taskRetriesAnInterruptedTicketReadBeforeNativeConfirmation() throws Exception {
        UUID volumeId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var store = org.mockito.Mockito.spy(new LaunchTicketStore(
                    lease.launchDirectory(), volumeId, worker.workerId(), new ObjectMapper()));
            var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
            when(platform.spawn(any(), any(), any())).thenReturn(mock(Process.class));
            when(platform.stopAndConfirm(any(), any())).thenReturn(ExitEvidence.treeReaped());
            var recycle = new WorkerRecycle(Duration.ofMillis(100), status -> {});
            var processes = new WorkerRunProcesses(lease, volumeId, worker,
                    new ManagedProcessController(store, platform), null, recycle);
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            try (var writer = processes.activities().enterWriter(runId); var task = processes.beginTask(Duration.ofSeconds(1))) {
                processes.spawn(new ProcessExecutionRequest(runId, List.of("/bin/true"), volume,
                        10, null, null, true));
                var ticket = store.readAll().getFirst();
                org.mockito.Mockito.doThrow(new java.nio.channels.ClosedByInterruptException())
                        .doCallRealMethod().when(store).requireStored(ticket);
            }
            assertTrue(Thread.interrupted());
            assertFalse(recycle.isQuarantined());
            assertFalse(processes.activities().hasUnconfirmedProcesses(runId));
            assertTrue(store.readAll().isEmpty());
            org.mockito.Mockito.verify(platform).stopAndConfirm(any(), any());
        }
    }

    @Test
    void manualStopCanFinishRetirementAfterTheConfirmedTicketFileWasAlreadyDeleted() throws Exception {
        UUID volumeId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var store = org.mockito.Mockito.spy(new LaunchTicketStore(
                    lease.launchDirectory(), volumeId, worker.workerId(), new ObjectMapper()));
            var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
            when(platform.spawn(any(), any(), any())).thenReturn(mock(Process.class));
            when(platform.stopAndConfirm(any(), any())).thenReturn(ExitEvidence.treeReaped());
            var controller = new ManagedProcessController(store, platform);
            var processes = new WorkerRunProcesses(lease, volumeId, worker, controller);
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            var process = processes.spawn(new ProcessExecutionRequest(runId, List.of("/bin/true"), volume,
                    10, null, null, true));
            var ticket = store.readAll().getFirst();
            doAnswer(call -> {
                call.callRealMethod();
                throw new IOException("Directory sync acknowledgement was lost");
            }).doCallRealMethod().when(store).retire(ticket);

            assertThrows(IOException.class, () -> processes.stopAndConfirm(process, Duration.ofSeconds(1)));
            assertTrue(store.readAll().isEmpty());
            assertEquals(List.of(ticket), controller.findRunLaunches(runId));
            assertTrue(processes.activities().hasUnconfirmedProcesses(runId));

            assertTrue(processes.stopRun(runId, Duration.ofSeconds(1)));
            assertTrue(controller.readLaunches().isEmpty());
            assertFalse(processes.activities().hasUnconfirmedProcesses(runId));
            org.mockito.Mockito.verify(platform).stopAndConfirm(any(), any());
        }
    }

    @Test
    void manualStopAndTaskCleanupShareExitEvidenceAndLeaveAnotherRunAlone() throws Exception {
        UUID volumeId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID siblingId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId());
             var executor = Executors.newFixedThreadPool(2)) {
            var store = new LaunchTicketStore(lease.launchDirectory(), volumeId, worker.workerId(), new ObjectMapper());
            var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
            when(platform.spawn(any(), any(), any())).thenReturn(mock(Process.class), mock(Process.class));
            var recycle = new WorkerRecycle(Duration.ofMillis(100), status -> {});
            var processes = new WorkerRunProcesses(lease, volumeId, worker, new ManagedProcessController(store, platform),
                    null, recycle);
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            var sibling = processes.spawn(new ProcessExecutionRequest(siblingId, List.of("/bin/true"), volume,
                    10, null, null, true));

            var stopping = new CountDownLatch(1);
            var manualSignal = new CountDownLatch(1);
            var interruptedStop = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var stopSignals = new java.util.concurrent.atomic.AtomicInteger();
            var cleanupCount = new java.util.concurrent.atomic.AtomicInteger();
            var confirmedExitCount = new java.util.concurrent.atomic.AtomicInteger();
            doAnswer(call -> {
                if (stopSignals.incrementAndGet() >= 2) {
                    manualSignal.countDown();
                }
                return null;
            }).when(platform).requestStop(any());
            when(platform.stopAndConfirm(any(), any())).thenAnswer(call -> {
                var ticket = (LaunchTicket) call.getArgument(0);
                if (ticket.runId().equals(runId)) {
                    stopping.countDown();
                    try {
                        assertTrue(release.await(3, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        interruptedStop.countDown();
                        throw interrupted;
                    }
                }
                confirmedExitCount.incrementAndGet();
                return ExitEvidence.treeReaped();
            });
            var taskFuture = executor.submit(() -> {
                try (var writer = processes.activities().enterWriter(runId); var task = processes.beginTask(Duration.ofSeconds(5))) {
                    var agent = processes.spawn(new ProcessExecutionRequest(runId, List.of("/bin/true"), volume,
                            10, null, null, true));
                    processes.afterTaskExit(agent, cleanupCount::incrementAndGet);
                }
                return null;
            });
            try {
                assertTrue(stopping.await(3, TimeUnit.SECONDS));
                var stopFuture = executor.submit(() -> processes.stopRun(runId, Duration.ofSeconds(5)));
                assertTrue(manualSignal.await(3, TimeUnit.SECONDS));
                assertTrue(interruptedStop.await(3, TimeUnit.SECONDS));
                assertFalse(stopFuture.isDone());
                release.countDown();
                assertTrue(stopFuture.get(5, TimeUnit.SECONDS));
                taskFuture.get(5, TimeUnit.SECONDS);
                assertEquals(1, cleanupCount.get());
                assertEquals(List.of(siblingId), store.readAll().stream().map(LaunchTicket::runId).toList());
                assertEquals(1, confirmedExitCount.get());
                assertFalse(recycle.isQuarantined());
                try (var writer = processes.activities().enterWriter(siblingId)) {
                    assertTrue(processes.activities().admitsTaskProgress(siblingId));
                }
            } finally {
                release.countDown();
                processes.stopAndConfirm(sibling, Duration.ofSeconds(2));
            }
        }
    }
}
