package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinuxCgroupProcessGroupsTest {
    @TempDir
    Path temp;

    @Test
    void requiresUnambiguousKernelEvidenceBeforeConfirmingAnEmptyGroup() throws IOException {
        assertTrue(LinuxCgroupProcessGroups.emptyEvent(List.of("populated 0", "frozen 0")));
        assertFalse(LinuxCgroupProcessGroups.emptyEvent(List.of("populated 1", "frozen 0")));
        assertThrows(IOException.class, () -> LinuxCgroupProcessGroups.emptyEvent(List.of("frozen 0")));
        assertThrows(IOException.class, () -> LinuxCgroupProcessGroups.emptyEvent(List.of("populated 00")));
        assertThrows(IOException.class, () -> LinuxCgroupProcessGroups.emptyEvent(List.of("populated 0", "populated 1")));
    }

    @Test
    void rejectsChangingTheBoundNamespaceWhileTicketsMayExist() throws Exception {
        var store = new LaunchTicketStore(temp.resolve("launches"), UUID.randomUUID(), "worker-0", new ObjectMapper());
        var first = Path.of("/sys/fs/cgroup/first");
        store.verifyLinuxRoot(first);
        store.bindLinuxRoot(first);
        store.verifyLinuxRoot(first);
        assertThrows(IOException.class, () -> store.verifyLinuxRoot(Path.of("/sys/fs/cgroup/other")));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @EnabledIfEnvironmentVariable(named = "HGSDLC_TEST_DELEGATED_CGROUP", matches = ".+")
    void kernelStopsABackgroundChildThatSurvivedTheLeader() throws Exception {
        Path volume = temp.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        String workerId = "test-worker-" + instanceId;
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, workerId)) {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, workerId, new ObjectMapper());
            var platform = LinuxCgroupProcessGroups.open(Path.of(System.getenv("HGSDLC_TEST_DELEGATED_CGROUP")),
                    lease, tickets);
            var controller = new ManagedProcessController(tickets, platform);
            var ticket = new LaunchTicket(instanceId, workerId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    volume, volume.resolve("stdout"), volume.resolve("stderr"));
            var request = new ProcessExecutionRequest(ticket.runId(),
                    List.of("/bin/sh", "-c", """
                            test -z "${HGSDLC_ENV_CANARY+x}${HGSDLC_SUPERVISOR_NONCE+x}" || exit 41
                            test "$HGSDLC_PROCESS_LAUNCH_ID" = "$1" || exit 42
                            (/bin/sleep 120) & echo $! > child.pid
                            """, "check", ticket.launchId().toString()),
                    volume, 10, ticket.stdoutPath(), ticket.stderrPath(), true);
            var process = controller.spawn(ticket, request).process();
            ProcessHandle child = null;
            try {
                assertTrue(process.waitFor(5, TimeUnit.SECONDS));
                assertEquals(0, process.exitValue());
                child = ProcessHandle.of(Long.parseLong(Files.readString(volume.resolve("child.pid")).strip()))
                        .orElseThrow();
                assertTrue(child.isAlive());
                var evidence = controller.stopAndConfirm(ticket, Duration.ofSeconds(4));
                assertTrue(evidence.groupExited(), evidence.diagnostic());
                child.onExit().get(5, TimeUnit.SECONDS);
                assertTrue(tickets.readAll().isEmpty());
            } finally {
                if (child != null && child.isAlive()) {
                    child.destroyForcibly();
                }
                process.getOutputStream().close();
            }
        }
    }
}
