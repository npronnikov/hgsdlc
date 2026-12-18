package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnabledOnOs(OS.MAC)
class ManagedWorkerExecutionTest {
    @TempDir
    Path temp;

    @Test
    void standardShellAndGitCompleteOnlyAfterTheirExternalGroupsStop() throws Exception {
        Path volume = temp.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var worker = new Identity("worker-0", UUID.randomUUID());
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId())) {
            var mapper = new ObjectMapper();
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(), mapper);
            var controller = new ManagedProcessController(tickets, new MacOsProcessGroups(tickets));
            var groups = new WorkerRunProcesses(lease, instanceId, worker, controller);
            groups.recoverPreviousLaunches(Duration.ofSeconds(4));
            var executor = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(mock(ExecutionRunRepository.class)), groups);
            var git = new RunGitCommandRunner(executor, mock(GitOperationProperties.class));
            var shellId = UUID.randomUUID();
            var request = new ProcessExecutionRequest(shellId,
                    List.of("/bin/sh", "-c",
                            "(/bin/sleep 120) & echo $! > shell-child.pid; echo shell-completed"),
                    volume, 10, volume.resolve("shell.out"), volume.resolve("shell.err"), true);

            var result = executor.execute(request);
            assertEquals(0, result.exitCode());
            assertEquals("shell-completed", result.stdout().trim());
            assertStopped(volume.resolve("shell-child.pid"));
            assertTrue(tickets.readAll().isEmpty());

            var gitId = UUID.randomUUID();
            var gitResult = git.runGitCommand(gitId,
                    List.of("git", "-c", "alias.background=!(/bin/sleep 120) & echo $! > git-child.pid",
                            "background"),
                    volume, 10, volume.resolve("git.out"), volume.resolve("git.err"));
            assertEquals(0, gitResult.exitCode(), gitResult.stderr());
            assertStopped(volume.resolve("git-child.pid"));
            assertTrue(tickets.readAll().isEmpty());
        }
    }

    @Test
    void standardAcpStopConfirmsItsGroupWithoutStoppingAnotherRun() throws Exception {
        Path volume = temp.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var worker = new Identity("worker-0", UUID.randomUUID());
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId())) {
            var mapper = new ObjectMapper();
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(), mapper);
            var controller = new ManagedProcessController(tickets, new MacOsProcessGroups(tickets));
            var groups = new WorkerRunProcesses(lease, instanceId, worker, controller);
            groups.recoverPreviousLaunches(Duration.ofSeconds(4));
            var settings = mock(AcpProcessSettings.class);
            Path peer = volume.resolve("acp-peer");
            when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn(
                    "(/bin/sleep 120) & echo $! > acp-child.pid; " + AcpShellFixture.command(peer, "normal"));
            var launcher = new AcpProcessLauncher(settings, mapper, groups);
            var anotherId = UUID.randomUUID();
            var another = groups.spawn(new ProcessExecutionRequest(anotherId, List.of("/bin/sleep", "120"),
                    volume, 120, null, null, true));
            try {
                var started = launcher.start("qwen", volume, UUID.randomUUID(), List.of(), Map.of(),
                        Duration.ofSeconds(5));
                try {
                    assertEquals(2, tickets.readAll().size());
                } finally {
                    launcher.stop(started);
                }
                assertStopped(volume.resolve("acp-child.pid"));
                assertTrue(another.isAlive());
                assertEquals(List.of(anotherId), tickets.readAll().stream().map(LaunchTicket::runId).toList());
            } finally {
                groups.stopAndConfirm(another, Duration.ofSeconds(4));
                AcpShellFixture.cleanup(peer);
            }
            assertTrue(tickets.readAll().isEmpty());
        }
    }

    @Test
    void replacementAcpWaitsForThePreviousGroupEvenAfterItsLeaderExits() throws Exception {
        Path volume = temp.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var worker = new Identity("worker-0", UUID.randomUUID());
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId())) {
            var mapper = new ObjectMapper();
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(), mapper);
            var controller = new ManagedProcessController(tickets, new MacOsProcessGroups(tickets));
            var groups = new WorkerRunProcesses(lease, instanceId, worker, controller);
            groups.recoverPreviousLaunches(Duration.ofSeconds(4));
            var settings = mock(AcpProcessSettings.class);
            var runs = mock(ExecutionRunRepository.class);
            var workspace = mock(RunWorkspacePaths.class);
            var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING).build();
            when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(1, 1, 1));
            when(runs.findById(run.getId())).thenReturn(Optional.of(run));
            when(workspace.resolveRunRoot(run.getWorkspaceRoot(), run.getId())).thenReturn(volume);
            Path firstPeer = volume.resolve("first-peer");
            Path secondPeer = volume.resolve("second-peer");
            when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn(
                    "(/bin/sleep 120) & echo $! > old-child.pid; "
                            + AcpShellFixture.command(firstPeer, "initialize-then-exit"),
                    AcpShellFixture.command(secondPeer, "normal"));
            var manager = new AcpProcessManager(settings, workspace, new WorkerRunProcessStateService(runs), mapper,
                    mock(org.springframework.context.ApplicationEventPublisher.class),
                    new AcpProcessLauncher(settings, mapper, groups), Duration.ofMillis(300));
            try {
                var old = manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen");
                assertTrue(old.process().waitFor(5, TimeUnit.SECONDS));
                long childPid = Long.parseLong(Files.readString(volume.resolve("old-child.pid")).strip());
                assertTrue(ProcessHandle.of(childPid).orElseThrow().isAlive());
                assertEquals(1, manager.liveCount());
                assertTrue(manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen").process().isAlive());
                assertStopped(volume.resolve("old-child.pid"));
                assertEquals(1, tickets.readAll().size());
            } finally {
                manager.stop(run.getId(), "test finished");
                for (var ticket : tickets.readAll()) {
                    controller.stopAndConfirm(ticket, Duration.ofSeconds(4));
                }
            }
        }
    }

    @Test
    void taskExitReleasesTheExactAcpSlotAfterItsNativeTreeStops() throws Exception {
        Path volume = temp.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var worker = new Identity("worker-0", UUID.randomUUID());
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId())) {
            var mapper = new ObjectMapper();
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(), mapper);
            var groups = new WorkerRunProcesses(lease, instanceId, worker,
                    new ManagedProcessController(tickets, new MacOsProcessGroups(tickets)));
            groups.recoverPreviousLaunches(Duration.ofSeconds(4));
            var settings = mock(AcpProcessSettings.class);
            var runs = mock(ExecutionRunRepository.class);
            var workspace = mock(RunWorkspacePaths.class);
            var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING).build();
            when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(1, 0, 0));
            when(runs.findById(run.getId())).thenReturn(Optional.of(run));
            when(workspace.resolveRunRoot(run.getWorkspaceRoot(), run.getId())).thenReturn(volume);
            Path peer = volume.resolve("task-peer");
            when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn(
                    "(/bin/sleep 120) & echo $! > task-child.pid; " + AcpShellFixture.command(peer, "normal"));
            var events = mock(org.springframework.context.ApplicationEventPublisher.class);
            var manager = new AcpProcessManager(settings, workspace, new WorkerRunProcessStateService(runs), mapper, events,
                    new AcpProcessLauncher(settings, mapper, groups), Duration.ofMillis(300));
            try {
                try (var writer = groups.activities().enterWriter(run.getId());
                     var tick = groups.beginTask(Duration.ofSeconds(5))) {
                    var agent = manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen");
                    assertEquals(1, manager.liveCount());
                    assertEquals(1, tickets.readAll().size());
                    assertTrue(agent.process().isAlive());
                }
                assertStopped(volume.resolve("task-child.pid"));
                assertTrue(tickets.readAll().isEmpty());
                assertEquals(0, manager.liveCount());
                manager.stop(run.getId(), "already stopped");
                org.mockito.Mockito.verify(events).publishEvent(
                        org.mockito.ArgumentMatchers.isA(ru.hgd.sdlc.application.execution.event.AcpSlotFreedEvent.class));
            } finally {
                manager.stop(run.getId(), "test finished");
                AcpShellFixture.cleanup(peer);
            }
        }
    }

    @Test
    void stopCannotFinishWhileTheStandardShellAdapterCanStillSpawn() throws Exception {
        Path volume = temp.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var worker = new Identity("worker-0", UUID.randomUUID());
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId());
             var executor = Executors.newSingleThreadExecutor()) {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(),
                    new ObjectMapper());
            var nativeGroups = new MacOsProcessGroups(tickets);
            var enteredLaunch = new CountDownLatch(1);
            var releaseLaunch = new CompletableFuture<Void>();
            var platform = new ManagedProcessController.PlatformProcessGroups() {
                @Override
                public Process spawn(LaunchTicket ticket, ProcessExecutionRequest request) throws java.io.IOException {
                    enteredLaunch.countDown();
                    releaseLaunch.join();
                    return nativeGroups.spawn(ticket, request);
                }

                @Override
                public ExitEvidence stopAndConfirm(LaunchTicket ticket, Duration timeout)
                        throws java.io.IOException, InterruptedException {
                    return nativeGroups.stopAndConfirm(ticket, timeout);
                }
            };
            var groups = new WorkerRunProcesses(lease, instanceId, worker, new ManagedProcessController(tickets, platform));
            groups.recoverPreviousLaunches(Duration.ofSeconds(4));
            var adapter = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(mock(ExecutionRunRepository.class)), groups);
            var run = UUID.randomUUID();
            var launched = executor.submit(() -> {
                try {
                    adapter.execute(new ProcessExecutionRequest(run,
                            List.of("/bin/sh", "-c", "/bin/sleep 120 && : > late-write"),
                            volume, 10, volume.resolve("stdout"), volume.resolve("stderr"), true));
                } catch (java.io.IOException stopped) {
                    // The Stop may interrupt the Java writer before its native process exits.
                }
            });
            try {
                assertTrue(enteredLaunch.await(3, TimeUnit.SECONDS));
                assertFalse(groups.stopRun(run, Duration.ofMillis(100)));
                assertEquals(1, tickets.readAll().size());
                releaseLaunch.complete(null);
                assertTrue(groups.stopRun(run, Duration.ofSeconds(4)));
                launched.get(3, TimeUnit.SECONDS);
                assertTrue(tickets.readAll().isEmpty());
                assertFalse(Files.exists(volume.resolve("late-write")));
            } finally {
                releaseLaunch.complete(null);
                groups.stopRun(run, Duration.ofSeconds(4));
            }
        }
    }

    @Test
    void stopOfOneRunRequiresExternalExitAndCompletionOfAlreadyAdmittedJavaWrites() throws Exception {
        Path volume = temp.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var worker = new Identity("worker-0", UUID.randomUUID());
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId());
             var executor = Executors.newSingleThreadExecutor()) {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(),
                    new ObjectMapper());
            var controller = new ManagedProcessController(tickets, new MacOsProcessGroups(tickets));
            var groups = new WorkerRunProcesses(lease, instanceId, worker, controller);
            groups.recoverPreviousLaunches(Duration.ofSeconds(4));
            var run = UUID.randomUUID();
            var sibling = UUID.randomUUID();
            var firstRequest = new ProcessExecutionRequest(run, List.of("/bin/sleep", "120"),
                    volume, 120, null, null, true);
            var first = groups.spawn(firstRequest);
            var second = groups.spawn(new ProcessExecutionRequest(sibling, List.of("/bin/sleep", "120"),
                    volume, 120, null, null, true));
            var writerEntered = new CountDownLatch(1);
            var finishWriter = new CompletableFuture<Void>();
            var write = executor.submit(() -> {
                try (var permit = groups.activities().enterWriter(run)) {
                    writerEntered.countDown();
                    finishWriter.join();
                }
            });
            try {
                assertTrue(writerEntered.await(3, TimeUnit.SECONDS));
                assertFalse(groups.stopRun(run, Duration.ofMillis(500)));
                assertTrue(first.waitFor(3, TimeUnit.SECONDS));
                assertTrue(second.isAlive());
                assertThrows(ProcessCancelledException.class, () -> groups.spawn(firstRequest));

                finishWriter.complete(null);
                write.get(3, TimeUnit.SECONDS);
                assertTrue(groups.stopRun(run, Duration.ofSeconds(2)));
                Path lateOutput = volume.resolve("late-output");
                var processAdapter = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(mock(ExecutionRunRepository.class)), groups);
                assertThrows(ProcessCancelledException.class, () -> processAdapter.execute(new ProcessExecutionRequest(
                        run, List.of("/bin/true"), volume, 10, lateOutput.resolve("stdout"),
                        lateOutput.resolve("stderr"), true)));
                assertFalse(Files.exists(lateOutput));

                Path lateAcp = volume.resolve("late-acp");
                var settings = mock(AcpProcessSettings.class);
                when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn("/bin/true");
                var launcher = new AcpProcessLauncher(settings, new ObjectMapper(), groups);
                assertThrows(AcpRuntimeException.class, () -> launcher.start("qwen", lateAcp, run,
                        List.of(), Map.of(), Duration.ofSeconds(1)));
                assertFalse(Files.exists(lateAcp));
                assertEquals(List.of(sibling), tickets.readAll().stream().map(LaunchTicket::runId).toList());
                assertTrue(second.isAlive());
            } finally {
                finishWriter.complete(null);
                groups.stopRun(run, Duration.ofSeconds(4));
                groups.stopRun(sibling, Duration.ofSeconds(4));
                first.getOutputStream().close();
                second.getOutputStream().close();
            }
        }
    }

    private void assertStopped(Path pidFile) throws Exception {
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        var member = ProcessHandle.of(pid);
        if (member.isPresent()) {
            member.get().onExit().get(3, TimeUnit.SECONDS);
        }
    }
}
