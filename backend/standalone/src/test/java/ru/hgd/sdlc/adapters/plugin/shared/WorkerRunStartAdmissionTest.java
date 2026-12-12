package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry.RunStoppingException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerRunStartAdmissionTest {
    @TempDir
    Path volume;

    @Test
    void startupReceiptPrecedesAnActiveGenerationAndWriterAdmission() throws Exception {
        UUID volumeId = UUID.randomUUID();
        var worker = new Identity("worker-0", UUID.randomUUID());
        UUID pod = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId())) {
            var mapper = new ObjectMapper();
            var receipt = new AtomicReference<byte[]>();
            var fence = new PreviousWriterFence(ignored -> null, ignored -> receipt.get(), pod,
                    lease.launchDirectory().resolveSibling("generations"), volumeId, worker.workerId(), mapper);
            var controller = mock(ManagedProcessController.class);
            var processes = new WorkerRunProcesses(lease, volumeId, worker, controller, fence, null);

            processes.recordPreparingGeneration();
            assertTrue(fence.hasRecordedGenerations());
            assertEquals(Set.of(), fence.unresolvedGenerations());
            assertFalse(processes.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            assertFalse(processes.previousWritersGone());

            var record = mapper.createObjectNode().put("version", 1).put("workerId", worker.workerId())
                    .put("volumeId", volumeId.toString()).put("incarnationId", worker.incarnationId().toString())
                    .put("kind", "LIVE_CONTAINER_BOUND").put("podUid", UUID.randomUUID().toString())
                    .put("containerId", "a".repeat(64));
            receipt.set(mapper.writeValueAsBytes(record));
            assertFalse(processes.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            assertEquals(Set.of(), fence.unresolvedGenerations());

            record.put("podUid", pod.toString()).put("containerId", "truncated");
            receipt.set(mapper.writeValueAsBytes(record));
            assertFalse(processes.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            record.put("containerId", "a".repeat(64));
            receipt.set(mapper.writeValueAsBytes(record));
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
            var mapper = new ObjectMapper();
            var ticket = new LaunchTicket(volumeId, worker.workerId(), previous, UUID.randomUUID(),
                    UUID.randomUUID(), volume, null, null);
            var controller = mock(ManagedProcessController.class);
            when(controller.readLaunches()).thenReturn(List.of(ticket), List.of());
            var proof = mapper.createObjectNode().put("version", 1).put("workerId", worker.workerId())
                    .put("volumeId", volumeId.toString()).put("incarnationId", previous.toString())
                    .put("kind", "CONTAINER_TERMINATED");
            var external = new AtomicReference<>(mapper.writeValueAsBytes(proof));
            var fence = new PreviousWriterFence(ignored -> external.get(),
                    lease.launchDirectory().resolveSibling("generations"), volumeId, worker.workerId(), mapper);
            doAnswer(call -> {
                external.set(null);
                throw new IOException("Retirement interrupted after deleting the ticket");
            }).when(controller).retireFencedLaunches(Set.of(previous));

            var first = new WorkerRunProcesses(lease, volumeId, worker, controller, fence, null);
            assertThrows(IOException.class, () -> first.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
            assertEquals(Set.of(previous), fence.unresolvedGenerations());
            var replacement = new Identity(worker.workerId(), UUID.randomUUID());
            var restarted = new WorkerRunProcesses(lease, volumeId, replacement, controller, fence, null);
            assertFalse(restarted.tryRecoverPreviousLaunches(Duration.ofSeconds(1)));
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
            when(fence.allowsRecovery(Set.of())).thenReturn(true);
            when(fence.allowsWriterAdmission(worker.incarnationId())).thenReturn(true);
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
            var launch = executor.submit(() -> processes.spawn(new ProcessExecutionRequest(runId,
                    List.of("/bin/true"), volume, 10, null, null, true)));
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
}
