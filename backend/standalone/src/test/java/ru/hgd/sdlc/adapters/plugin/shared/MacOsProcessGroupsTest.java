package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledOnOs(OS.MAC)
class MacOsProcessGroupsTest {
    @TempDir
    Path temp;

    @Test
    void canaryStaysOutOfPosixPayload() throws Exception {
        var ticket = new LaunchTicket(UUID.randomUUID(), "worker-0", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), temp, temp.resolve("stdout.log"), temp.resolve("stderr.log"));
        var tickets = new LaunchTicketStore(temp.resolve("launches"), ticket.instanceId(), ticket.workerId(),
                new ObjectMapper());
        var controller = new ManagedProcessController(tickets, new MacOsProcessGroups(tickets));
        var command = List.of("/bin/sh", "-c", """
                test -z "${HGSDLC_ENV_CANARY+x}${HGSDLC_SUPERVISOR_NONCE+x}" || exit 41
                test "$HGSDLC_PROCESS_LAUNCH_ID" = "$1" || exit 42
                test "$JOB" = requested || exit 43
                /bin/sh -c 'test -z "${HGSDLC_ENV_CANARY+x}" && test "$JOB" = requested'
                """, "check", ticket.launchId().toString());
        var request = new ProcessExecutionRequest(ticket.runId(), command, temp,
                java.util.Map.of("JOB", "requested"), 10, ticket.stdoutPath(), ticket.stderrPath(), true);
        var child = controller.spawn(ticket, request).process();
        try {
            assertTrue(child.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
        } finally {
            assertTrue(controller.stopAndConfirm(ticket, Duration.ofSeconds(4)).groupExited());
        }
    }

    @Test
    void confirmsExitOfABackgroundChildAfterTheGroupLeaderHasExited() throws Exception {
        var ticket = new LaunchTicket(UUID.randomUUID(), "worker-0", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), temp, temp.resolve("stdout.log"), temp.resolve("stderr.log"));
        var tickets = new LaunchTicketStore(temp.resolve("launches"), ticket.instanceId(), ticket.workerId(),
                new ObjectMapper());
        var controller = new ManagedProcessController(tickets, new MacOsProcessGroups(tickets));
        var request = new ProcessExecutionRequest(ticket.runId(),
                List.of("/bin/sh", "-c", "/bin/sleep 120 & echo $! > descendant.pid"),
                ticket.workingDirectory(), 10, ticket.stdoutPath(), ticket.stderrPath(), true);
        var started = controller.spawn(ticket, request);
        ProcessHandle child = null;
        try {
            assertTrue(started.process().waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, started.process().exitValue(), Files.readString(ticket.stderrPath()));
            child = ProcessHandle.of(Long.parseLong(Files.readString(temp.resolve("descendant.pid")).trim()))
                    .orElseThrow();
            assertTrue(child.isAlive());
            assertTrue(tickets.readProcessIdentity(ticket).isPresent());
            var evidence = controller.stopAndConfirm(ticket, Duration.ofSeconds(4));
            assertTrue(evidence.groupExited(), evidence.diagnostic());
            assertTrue(tickets.readAll().isEmpty());
            child.onExit().get(5, TimeUnit.SECONDS);
            assertFalse(child.isAlive());
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
            }
            if (started.process().isAlive()) {
                started.process().destroyForcibly();
            }
            started.process().getOutputStream().close();
        }
    }

    @Test
    void refusesToSignalAReusedPidWithoutTheRecordedBirthOrMarker() throws Exception {
        var actual = new LaunchTicket(UUID.randomUUID(), "worker-0", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), temp, null, null);
        var tickets = new LaunchTicketStore(temp.resolve("launches"), actual.instanceId(), actual.workerId(),
                new ObjectMapper());
        var controller = new ManagedProcessController(tickets, new MacOsProcessGroups(tickets));
        var request = new ProcessExecutionRequest(actual.runId(), List.of("/bin/sleep", "120"),
                temp, 120, null, null, true);
        var foreign = controller.spawn(actual, request).process();
        try {
            var outdated = new LaunchTicket(actual.instanceId(), actual.workerId(), UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), temp, null, null);
            var identity = tickets.readProcessIdentity(actual).orElseThrow();
            tickets.persist(outdated);
            tickets.recordProcessIdentity(outdated, new PosixProcessIdentity(identity.pid(), identity.groupId(),
                    identity.birth().minusSeconds(10)));

            var evidence = controller.stopAndConfirm(outdated, Duration.ofSeconds(2));
            assertFalse(evidence.groupExited());
            assertTrue(foreign.isAlive());
            assertTrue(tickets.readAll().contains(outdated));
        } finally {
            controller.stopAndConfirm(actual, Duration.ofSeconds(4));
            foreign.getOutputStream().close();
        }
    }

    @Test
    void replacementJvmFindsTheSuspendedChildWithoutADurablePid() throws Exception {
        Path volume = temp.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        String classpath = Stream.of(CrashedLauncher.class, LaunchTicket.class, ChecksumUtil.class,
                        com.sun.jna.Native.class,
                        ObjectMapper.class, com.fasterxml.jackson.core.JsonFactory.class,
                        com.fasterxml.jackson.annotation.JsonProperty.class)
                .map(type -> type.getProtectionDomain().getCodeSource().getLocation().getPath())
                .distinct().collect(Collectors.joining(File.pathSeparator));
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath, CrashedLauncher.class.getName(), volume.toString(), instanceId.toString())
                .redirectError(volume.resolve("crash-fixture.stderr").toFile()).start();
        ProcessHandle child = null;
        try {
            var ready = volume.resolve("suspended-child.pid");
            await().atMost(Duration.ofSeconds(10)).until(() -> Files.exists(ready) && Files.size(ready) > 0
                    || !process.isAlive());
            assertTrue(process.isAlive(), () -> readFixtureError(volume));
            child = ProcessHandle.of(Long.parseLong(Files.readString(ready))).orElseThrow();
            assertTrue(child.isAlive());
            assertFalse(Files.exists(volume.resolve("unexpected-execution")));

            process.destroyForcibly();
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, "worker-0")) {
                var store = new LaunchTicketStore(lease.launchDirectory(), instanceId, "worker-0", new ObjectMapper());
                var ticket = store.readAll().getFirst();
                assertTrue(store.readProcessIdentity(ticket).isEmpty());
                var controller = new ManagedProcessController(store, new MacOsProcessGroups(store));
                var evidence = controller.stopAndConfirm(ticket, Duration.ofSeconds(4));
                assertTrue(evidence.groupExited(), evidence.diagnostic());
                assertTrue(store.readAll().isEmpty());
            }
            child.onExit().get(5, TimeUnit.SECONDS);
            assertFalse(Files.exists(volume.resolve("unexpected-execution")));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
            }
        }
    }

    private String readFixtureError(Path volume) {
        try {
            return Files.readString(volume.resolve("crash-fixture.stderr"));
        } catch (java.io.IOException failure) {
            return failure.getMessage();
        }
    }

    public static final class CrashedLauncher {
        public static void main(String[] args) throws Exception {
            Path volume = Path.of(args[0]);
            UUID instanceId = UUID.fromString(args[1]);
            try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, "worker-0")) {
                var store = new LaunchTicketStore(lease.launchDirectory(), instanceId, "worker-0", new ObjectMapper());
                var ticket = new LaunchTicket(instanceId, "worker-0", UUID.randomUUID(), UUID.randomUUID(),
                        UUID.randomUUID(), volume, null, null);
                store.persist(ticket);
                var request = new ProcessExecutionRequest(ticket.runId(),
                        List.of("/bin/sh", "-c", ": > unexpected-execution"), volume, 10, null, null, true);
                var suspended = PosixChildProcess.spawn(request, ticket.launchId(), null);
                Files.writeString(volume.resolve("suspended-child.pid"), Long.toString(suspended.pid()));
                try {
                    System.in.read();
                } finally {
                    suspended.destroyForcibly();
                }
            }
        }
    }

    @Test
    void persistsTheOsIdentityBeforeTheChildCanReadStdinOrTouchTheWorkspace() throws Exception {
        var ticket = new LaunchTicket(UUID.randomUUID(), "worker-0", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), temp, null, null);
        var directory = temp.resolve("launches");
        var tickets = new LaunchTicketStore(directory, ticket.instanceId(), ticket.workerId(), new ObjectMapper());
        var controller = new ManagedProcessController(tickets, new MacOsProcessGroups(tickets));
        var request = new ProcessExecutionRequest(ticket.runId(),
                List.of("/bin/sh", "-c", "test -s \"$1\" && IFS= read -r line && printf '%s' \"$line\"",
                        "fixture", directory.resolve(ticket.launchId() + ".identity").toString()),
                temp, 10, null, null, true);
        var process = controller.spawn(ticket, request).process();
        try {
            var identity = tickets.readProcessIdentity(ticket).orElseThrow();
            assertEquals(process.pid(), identity.pid());
            assertEquals(process.pid(), identity.groupId());
            assertEquals(process.info().startInstant().orElseThrow(), identity.birth());
            try (var input = process.getOutputStream()) {
                input.write("ready\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            try (var output = process.getInputStream()) {
                assertEquals("ready", new String(output.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
            assertTrue(controller.stopAndConfirm(ticket, Duration.ofSeconds(3)).groupExited());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            process.getErrorStream().close();
        }
    }
}
