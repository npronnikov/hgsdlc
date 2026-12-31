package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.plugin.shared.LinuxSubreaperProcessLauncher.PayloadExecException;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.Sandbox;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnabledOnOs({OS.LINUX, OS.MAC})
class LinuxSubreaperProcessLauncherTest {
    private static final Duration WAIT = Duration.ofSeconds(5);
    @TempDir
    Path workspace;
    private Path controlRoot;
    private LinuxSubreaperProcessLauncher launcher;
    private LaunchTicket ticket;

    @AfterEach
    void cleanUp() throws Exception {
        try {
            if (launcher != null) {
                launcher.stopAndConfirm(ticket, WAIT);
            }
        } finally {
            if (controlRoot != null) {
                Files.deleteIfExists(controlRoot);
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "HGSDLC_ENV_CANARY", matches = "synthetic-only")
    void helperAndSelfCheckWithJvmCanary() throws Exception {
        assertTrue("synthetic-only".equals(System.getenv("HGSDLC_ENV_CANARY")));
        var request = prepare("exit");
        var process = launcher.spawn(ticket, request);
        assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        assertEquals(37, process.exitValue());
        assertTrue(Files.exists(workspace.resolve("booted")));
        assertTrue(Map.of("HGSDLC_SUPERVISOR_CHECK_DIRECTORY", workspace.toString()).equals(
                LinuxSubreaperProcessLauncher.selfCheckCommand(workspace.resolve("helper"), workspace).environment()));
    }

    @Test
    void selfCheckUsesAndCleansItsOwnDirectoryUnderTheControlRoot() throws Exception {
        var executable = selfCheckFixture("");

        open(executable);

        Path probes = Path.of(Files.readString(workspace.resolve("probe-directory")));
        assertEquals(controlRoot, probes.getParent());
        assertFalse(Files.exists(probes));
    }

    @Test
    void interruptedSelfCheckCanFinishItsCleanupBeforeStartupExits() throws Exception {
        var executable = selfCheckFixture("""
                until test -f "${0%/*}/release"; do sleep 0.02; done
                touch "${0%/*}/probe-finished"
                """);
        var result = new CompletableFuture<Throwable>();
        Thread opening = Thread.ofVirtual().start(() -> {
            try {
                open(executable);
                result.complete(null);
            } catch (Exception failure) {
                result.complete(failure);
            }
        });
        Path directoryFile = workspace.resolve("probe-directory");
        Path release = workspace.resolve("release");
        try {
            long deadline = System.nanoTime() + WAIT.toNanos();
            while (!Files.exists(directoryFile) && !result.isDone() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(Files.exists(directoryFile), () -> String.valueOf(result.getNow(null)));
            opening.interrupt();
            assertThrows(TimeoutException.class, () -> result.get(100, TimeUnit.MILLISECONDS));
            Files.createFile(release);
            assertInstanceOf(InterruptedException.class, result.get(5, TimeUnit.SECONDS));
            assertTrue(Files.exists(workspace.resolve("probe-finished")));
            assertFalse(Files.exists(Path.of(Files.readString(directoryFile))));
        } finally {
            Files.writeString(release, "");
            opening.join(WAIT.toMillis());
        }
    }

    @Test
    void returnsRootExitAndPayloadStreamsAfterBothCleanupProofs() throws Exception {
        var request = prepare("exit");
        Process process = launcher.spawn(ticket, request);
        assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        assertEquals(37, process.exitValue());
        assertEquals("payload stdout", new String(process.getInputStream().readAllBytes()));
        assertEquals("payload stderr", Files.readString(ticket.stderrPath()));
        assertTrue(launcher.stopAndConfirm(ticket, WAIT).groupExited());
        launcher.retired(ticket);
        assertFalse(launcher.stopAndConfirm(ticket, WAIT).groupExited());
    }

    @Test
    void deniedAdmissionSendsStopWithoutSendingStart() throws Exception {
        var request = prepare("denied");
        assertThrows(ProcessCancelledException.class, () -> launcher.spawn(ticket, request, () -> false));
        assertEquals("STOP", Files.readString(workspace.resolve("observed")));
        assertTrue(launcher.confirmedNeverStarted(ticket));
        assertEquals(ExitEvidence.neverStarted(), launcher.stopAndConfirm(ticket, WAIT));
    }

    @Test
    void signalExitIsReportedThroughTheProcessContract() throws Exception {
        var request = prepare("stop");
        Process process = launcher.spawn(ticket, request);
        launcher.requestStop(ticket);
        assertTrue(launcher.stopAndConfirm(ticket, WAIT).groupExited());
        assertEquals(143, process.waitFor());
    }

    @Test
    void aPositiveFrameFollowedByHelperFailureLeavesEvidenceUnconfirmed() throws Exception {
        var request = prepare("bad-exit");
        Process process = launcher.spawn(ticket, request);
        assertFalse(launcher.stopAndConfirm(ticket, WAIT).groupExited());
        assertThrows(IllegalStateException.class, process::exitValue);
    }

    @Test
    void lostStartedRetainsTheManagedProcessForStopAndDoesNotConfirmTheTree() throws Exception {
        var request = prepare("lost-started");
        var failure = assertThrows(StartUnconfirmedException.class, () -> launcher.spawn(ticket, request));
        assertTrue(failure.process().pid() > 1);
        assertThrows(IllegalStateException.class, failure.process()::exitValue);
        assertFalse(launcher.confirmedNeverStarted(ticket));
        assertFalse(launcher.stopAndConfirm(ticket, WAIT).groupExited());
    }

    @Test
    void execErrorIsDistinctFromPayloadExit127() throws Exception {
        Process process = launcherFor("exec-error");
        assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        var failure = assertThrows(PayloadExecException.class, process::exitValue);
        assertEquals(2, failure.errno());
        assertEquals(ExitEvidence.treeReaped(), launcher.stopAndConfirm(ticket, WAIT));
    }

    @Test
    void payloadExit127IsStillAnOrdinaryExit() throws Exception {
        Process process = launcherFor("exit-127");
        assertEquals(127, process.waitFor());
        assertEquals(ExitEvidence.treeReaped(), launcher.stopAndConfirm(ticket, WAIT));
    }

    private Process launcherFor(String scenario) throws Exception {
        var request = prepare(scenario);
        return launcher.spawn(ticket, request);
    }

    @Test
    void zeroHelperExitWithoutAConfirmationFailsClosed() throws Exception {
        var request = prepare("missing-ack");
        Process process = launcher.spawn(ticket, request);
        assertFalse(launcher.stopAndConfirm(ticket, WAIT).groupExited());
        assertThrows(IllegalStateException.class, process::exitValue);
    }

    @Test
    void mandatoryPermissionsRejectUnclassifiedAndRedirectedPaths() throws Exception {
        workspace = workspace.toRealPath();
        var request = prepare("landlock");
        assertThrows(IOException.class, () -> launcher.spawn(ticket, request));
        var root = workspace.toRealPath();
        var state = controlRoot.toRealPath().resolve("state");
        Files.createDirectory(state);
        var alias = Files.createSymbolicLink(root.resolve("redirect"), state);
        var sandbox = Sandbox.agent(
                root, alias, List.of(), false);
        assertThrows(IOException.class, () -> launcher.spawn(ticket, request.withSandbox(sandbox)));
        assertFalse(Files.exists(workspace.resolve("booted")));
        Files.delete(state);
    }

    @Test
    void sandboxFailureAfterStartedIsDistinctFromExit127() throws Exception {
        workspace = workspace.toRealPath();
        var request = prepare("landlock");
        var state = Files.createDirectory(controlRoot.resolve("state")).toRealPath();
        try {
            var sandbox = Sandbox.agent(
                    workspace.toRealPath(), state, List.of(), false);
            var process = launcher.spawn(ticket, request.withSandbox(sandbox));
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            assertThrows(LinuxSubreaperProcessLauncher.SandboxException.class, process::exitValue);
            assertTrue(launcher.stopAndConfirm(ticket, WAIT).groupExited());
        } finally {
            Files.delete(state);
        }
    }

    @Test
    void incompatibleHelperCannotReceiveStart() throws Exception {
        var request = prepare("legacy");
        assertThrows(IOException.class, () -> launcher.spawn(ticket, request));
        assertFalse(Files.exists(workspace.resolve("observed")));
    }

    @Test
    void anInvalidHandshakeNeverSendsStartAndDoesNotExfiltrateFrameContents() throws Exception {
        var request = prepare("wrong-identity");
        var failure = assertThrows(IOException.class, () -> launcher.spawn(ticket, request));
        assertFalse(failure.toString().contains("test-credential"));
        assertFalse(Files.exists(workspace.resolve("observed")));
        assertEquals(ExitEvidence.neverStarted(), launcher.stopAndConfirm(ticket, WAIT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"LD_LIBRARY_PATH", "GLIBC_TUNABLES"})
    void rejectsDynamicLoaderEnvironmentBeforeLaunchingHelper(String variable) throws Exception {
        var request = prepare("exit");
        var dangerous = new ProcessExecutionRequest(request.runId(), request.command(), request.workingDirectory(),
                Map.of(variable, "test-credential"), 0, null, request.stderrPath(), false);
        var failure = assertThrows(IOException.class, () -> launcher.spawn(ticket, dangerous));
        assertTrue(failure.getMessage().contains("loader"));
        assertFalse(failure.toString().contains("test-credential"));
        assertFalse(Files.exists(workspace.resolve("booted")));
        assertEquals(ExitEvidence.neverStarted(), launcher.stopAndConfirm(ticket, WAIT));
    }

    @Test
    void interruptedDeniedAdmissionCanStillConfirmTheHelperNeverStartedItsPayload() throws Exception {
        var request = prepare("denied");
        try {
            assertThrows(ProcessCancelledException.class, () -> launcher.spawn(ticket, request, () -> {
                Thread.currentThread().interrupt();
                return false;
            }));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals(ExitEvidence.neverStarted(), launcher.stopAndConfirm(ticket, WAIT));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @EnabledIfEnvironmentVariable(named = "HGSDLC_TEST_SUPERVISOR_BINARY", matches = ".+")
    void projectCommandUsesTheEntireRunButCannotReadTheJvmOrAdjacentRuns() throws Exception {
        workspace = workspace.toRealPath();
        var run = Files.createDirectories(workspace.resolve("runs/first"));
        var repo = Files.createDirectory(run.resolve("nested"));
        var state = Files.createDirectory(workspace.resolve("state"));
        var other = Files.createDirectories(workspace.resolve("runs/second"));
        Files.writeString(other.resolve("credentials"), "test-only");
        Files.writeString(run.resolve("credentials"), "test-only");
        Files.createSymbolicLink(repo.resolve("outside"), other.resolve("credentials"));
        var program = Files.writeString(repo.resolve(UUID.randomUUID().toString()), """
                #!/bin/sh
                set -eu
                read -r message
                test "$message" = ping
                test -z "${HGSDLC_WORKER_GIT_SSH_DIR+x}"
                test -r "$3/id_ed25519"
                test "$(cat ../credentials)" = test-only
                echo saved > ../result
                if cat outside >/dev/null 2>&1; then exit 31; fi
                if cat ../../second/credentials >/dev/null 2>&1; then exit 32; fi
                if (echo changed > "$2/changed") 2>/dev/null; then exit 33; fi
                if ( : < "$1" ) 2>/dev/null; then exit 34; fi
                setsid /bin/sh -c 'echo $$ > child; exec sleep 60' &
                while [ ! -s child ]; do sleep 0.02; done
                echo pong
                """);
        Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwx------"));
        var envFile = Path.of("/proc", Long.toString(ProcessHandle.current().pid()), "environ");
        // Compare open permission only. The test never reads the environment.
        var baseline = new ProcessBuilder("/bin/sh", "-c", "( : < \"$1\" ) 2>/dev/null",
                "check", envFile.toString()).start();
        assertTrue(baseline.waitFor(5, TimeUnit.SECONDS));
        System.out.println("JVM environ open permitted without Landlock = " + (baseline.exitValue() == 0));
        var sshDir = Files.createDirectory(workspace.resolve("git keys"));
        Files.createFile(sshDir.resolve("known_hosts"));
        Files.createFile(sshDir.resolve("id_ed25519"), PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("r--------")));
        var gitSsh = WorkerGitSsh.load(sshDir.toString(), true, run);
        open(Path.of(System.getenv("HGSDLC_TEST_SUPERVISOR_BINARY")), ignored -> {}, true, repo, gitSsh);
        var command = List.of("/bin/bash", "-lc", "exec \"$@\"", "probe", program.toString(),
                envFile.toString(), "/var/cache/hgsdlc/dependencies", sshDir.toString());
        var request = new ProcessExecutionRequest(ticket.runId(), command, repo,
                Map.of("HOME", state.toString(), WorkerGitSsh.ENV, other.toString()),
                0, null, ticket.stderrPath(), false).withSandbox(
                        new Sandbox(Sandbox.project(run).purpose(), run, state, List.of(), true));
        Process process = launcher.spawn(ticket, request);
        try (var input = process.getOutputStream()) {
            input.write("ping\n".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        assertEquals("pong", new String(process.getInputStream().readAllBytes()).strip());
        assertEquals("saved", Files.readString(run.resolve("result")).strip());
        assertFalse(Files.exists(Path.of("/proc", Files.readString(repo.resolve("child")).strip())));
        assertEquals(ExitEvidence.treeReaped(), launcher.stopAndConfirm(ticket, WAIT));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @EnabledIfEnvironmentVariable(named = "HGSDLC_TEST_SUPERVISOR_BINARY", matches = ".+")
    void confirmsDetachedWriterCleanupWithTheRealNativeBinary() throws Exception {
        open(Path.of(System.getenv("HGSDLC_TEST_SUPERVISOR_BINARY")));
        var command = List.of("/bin/sh", "-c",
                "test -z \"${HGSDLC_ENV_CANARY+x}${HGSDLC_SUPERVISOR_NONCE+x}\" || exit 41; "
                        + "test -z \"${HGSDLC_WORKER_GIT_SSH_DIR+x}\" || exit 43; "
                        + "test -n \"$HGSDLC_PROCESS_LAUNCH_ID\" || exit 42; "
                        + "setsid /bin/sh -c 'echo $$ > writer; exec sleep 60' & "
                        + "while [ ! -s writer ]; do sleep 0.02; done; printf native; exit 37");
        var request = new ProcessExecutionRequest(ticket.runId(), command, workspace,
                Map.of(WorkerGitSsh.ENV, "/tmp/untrusted"), 0, null, ticket.stderrPath(), false);
        Process process = launcher.spawn(ticket, request);
        assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        assertEquals(37, process.exitValue());
        assertEquals("native", new String(process.getInputStream().readAllBytes()));
        assertFalse(Files.exists(Path.of("/proc", Files.readString(workspace.resolve("writer")).trim())));
        assertEquals(ExitEvidence.treeReaped(), launcher.stopAndConfirm(ticket, WAIT));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @EnabledIfEnvironmentVariable(named = "HGSDLC_TEST_SUPERVISOR_BINARY", matches = ".+")
    void finalJudgeTaskConfirmsDetachedTreeWithTheRealNativeBinary() throws Exception {
        Path volume = workspace.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var worker = new Identity("worker-test", UUID.randomUUID());
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId())) {
            var mapper = new ObjectMapper();
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(), mapper);
            controlRoot = Files.createTempDirectory(Path.of("/tmp"), "hg-test-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            var notifications = new AtomicInteger();
            var supervisor = LinuxSubreaperProcessLauncher.open(Path.of(System.getenv("HGSDLC_TEST_SUPERVISOR_BINARY")),
                    controlRoot, tickets, mapper, ignored -> notifications.incrementAndGet());
            ManagedWorkerExecutionTest.assertFinalJudgeTask(volume, instanceId, worker, lease, tickets, supervisor,
                    mapper, "prompt-ok",
                    "setsid /bin/sh -c 'echo $$ > judge-child.pid; exec /bin/sleep 120' & "
                            + "while [ ! -s judge-child.pid ]; do sleep 0.02; done; ");
            assertEquals(0, notifications.get());
        }
    }

    @Test
    void readsFinalConfirmationWhenHelperExitsDuringLivenessCheck() throws Exception {
        var path = workspace.resolve("control.sock");
        var helper = mock(Process.class);
        try (var listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            listener.bind(UnixDomainSocketAddress.of(path)).configureBlocking(false);
            try (var peer = SocketChannel.open(listener.getLocalAddress());
                 var control = SupervisorControlChannel.accept(listener, helper, "ticket", "nonce",
                         Files.getOwner(path), new ObjectMapper(), SupervisorControlChannel.after(WAIT))) {
                when(helper.isAlive()).thenAnswer(invocation -> {
                    Channels.newOutputStream(peer).write("""
                            {"v":2,"ticket":"ticket","nonce":"nonce","type":"EXIT_CONFIRMED","reason":"ROOT_EXITED","rootExit":{"kind":"exitCode","value":0},"allChildrenReaped":true}
                            """.getBytes(StandardCharsets.UTF_8));
                    peer.shutdownOutput();
                    return false;
                });

                var frame = control.receive(SupervisorControlChannel.after(WAIT));
                assertEquals(ExitEvidence.treeReaped(), frame.evidence());
            }
        }
    }

    @Test
    void monitorQuarantinesLostHelperWithoutAnActiveStopCaller() throws Exception {
        var quarantined = new CountDownLatch(1);
        var notifications = new AtomicInteger();
        var request = prepare("missing-ack", reason -> {
            notifications.incrementAndGet();
            quarantined.countDown();
        });
        var process = launcher.spawn(ticket, request);

        assertTrue(quarantined.await(5, TimeUnit.SECONDS));
        assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        assertFalse(launcher.stopAndConfirm(ticket, WAIT).groupExited());
        assertEquals(1, notifications.get());
    }

    @Test
    void preStartHandshakeFailureDoesNotQuarantine() throws Exception {
        var notifications = new AtomicInteger();
        var request = prepare("wrong-identity", reason -> notifications.incrementAndGet());

        assertThrows(IOException.class, () -> launcher.spawn(ticket, request));
        assertEquals(ExitEvidence.neverStarted(), launcher.stopAndConfirm(ticket, WAIT));
        assertEquals(0, notifications.get());
    }

    @Test
    void validOrdinaryExitDoesNotQuarantine() throws Exception {
        var notifications = new AtomicInteger();
        var request = prepare("exit", reason -> notifications.incrementAndGet());
        var process = launcher.spawn(ticket, request);

        assertEquals(37, process.waitFor());
        assertTrue(launcher.stopAndConfirm(ticket, WAIT).groupExited());
        assertEquals(0, notifications.get());
    }

    @Test
    void anExpiredStopDeadlineQuarantinesBeforeLateExitEvidence() throws Exception {
        var quarantined = new CountDownLatch(1);
        var request = prepare("stop-delayed", reason -> quarantined.countDown());
        var process = launcher.spawn(ticket, request);
        var helperExit = ProcessHandle.of(process.pid()).orElseThrow().onExit();

        assertFalse(launcher.stopAndConfirm(ticket, Duration.ofMillis(50)).groupExited());
        assertTrue(quarantined.await(1, TimeUnit.SECONDS));
        helperExit.get(5, TimeUnit.SECONDS);
        assertFalse(launcher.stopAndConfirm(ticket, WAIT).groupExited());
    }

    private ProcessExecutionRequest prepare(String scenario) throws Exception {
        return prepare(scenario, ignored -> {});
    }

    private Path selfCheckFixture(String tail) throws IOException {
        var executable = workspace.resolve("self-check");
        Files.writeString(executable, """
                #!/bin/sh
                set -eu
                test "$1" = self-check
                test -z "${HGSDLC_SUPERVISOR_NONCE+x}${HGSDLC_PROCESS_LAUNCH_ID+x}"
                test -z "${CODEX_API_KEY+x}${ANTHROPIC_API_KEY+x}"
                touch "$HGSDLC_SUPERVISOR_CHECK_DIRECTORY/a" "$HGSDLC_SUPERVISOR_CHECK_DIRECTORY/b"
                printf '%s' "$HGSDLC_SUPERVISOR_CHECK_DIRECTORY" > "${0%/*}/probe-directory"
                """ + tail);
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        return executable;
    }

    private ProcessExecutionRequest prepare(String scenario, Consumer<String> quarantine) throws Exception {
        Path base = Path.of(SupervisorProtocolFixture.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path script = workspace.resolve("supervisor");
        Files.writeString(script, "#!/bin/sh\nexec " + quote(java.toString()) + " -cp " + quote(base.toString())
                + " " + SupervisorProtocolFixture.class.getName() + " \"$@\"\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        open(script, quarantine, "landlock".equals(scenario));
        return new ProcessExecutionRequest(ticket.runId(), List.of("payload", "argument with spaces"), workspace,
                Map.of("HGSDLC_TEST_SUPERVISOR_SCENARIO", scenario), 0, null, ticket.stderrPath(), false);
    }

    private void open(Path executable) throws Exception {
        open(executable, ignored -> {});
    }

    private void open(Path executable, Consumer<String> quarantine) throws Exception {
        open(executable, quarantine, false);
    }

    private void open(Path executable, Consumer<String> quarantine, boolean landlock) throws Exception {
        open(executable, quarantine, landlock, workspace);
    }

    private void open(Path executable, Consumer<String> quarantine, boolean landlock, Path cwd) throws Exception {
        open(executable, quarantine, landlock, cwd, null);
    }

    private void open(Path executable, Consumer<String> quarantine, boolean landlock, Path cwd, WorkerGitSsh ssh)
            throws Exception {
        var mapper = new ObjectMapper();
        ticket = new LaunchTicket(UUID.randomUUID(), "worker-test", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), cwd, null, workspace.resolve("stderr.txt"));
        var tickets = new LaunchTicketStore(workspace.resolve("tickets"), ticket.instanceId(), ticket.workerId(), mapper);
        tickets.persist(ticket);
        controlRoot = Files.createTempDirectory(Path.of("/tmp"), "hg-test-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        launcher = LinuxSubreaperProcessLauncher.open(executable, controlRoot, tickets, mapper, quarantine, landlock, ssh);
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
