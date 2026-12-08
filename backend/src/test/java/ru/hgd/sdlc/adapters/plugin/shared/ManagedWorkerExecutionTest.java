package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
            var executor = new DefaultProcessExecutionAdapter(mock(ExecutionRunRepository.class), groups);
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
            var settings = mock(SettingsService.class);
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

    private void assertStopped(Path pidFile) throws Exception {
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        var member = ProcessHandle.of(pid);
        if (member.isPresent()) {
            member.get().onExit().get(3, TimeUnit.SECONDS);
        }
    }
}
