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
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void confirmsDetachedWriterCleanupWithTheRealNativeBinary() throws Exception {
        open(Path.of(System.getenv("HGSDLC_TEST_SUPERVISOR_BINARY")));
        var command = List.of("/bin/sh", "-c",
                "setsid /bin/sh -c 'echo $$ > writer; exec sleep 60' & "
                        + "while [ ! -s writer ]; do sleep 0.02; done; printf native; exit 37");
        var request = new ProcessExecutionRequest(ticket.runId(), command, workspace,
                Map.of(), 0, null, ticket.stderrPath(), false);
        Process process = launcher.spawn(ticket, request);
        assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        assertEquals(37, process.exitValue());
        assertEquals("native", new String(process.getInputStream().readAllBytes()));
        assertFalse(Files.exists(Path.of("/proc", Files.readString(workspace.resolve("writer")).trim())));
        assertEquals(ExitEvidence.treeReaped(), launcher.stopAndConfirm(ticket, WAIT));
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

    private ProcessExecutionRequest prepare(String scenario, Consumer<String> quarantine) throws Exception {
        Path base = Path.of(SupervisorProtocolFixture.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path script = workspace.resolve("supervisor");
        Files.writeString(script, "#!/bin/sh\nexec " + quote(java.toString()) + " -cp " + quote(base.toString())
                + " " + SupervisorProtocolFixture.class.getName() + " \"$@\"\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        open(script, quarantine);
        return new ProcessExecutionRequest(ticket.runId(), List.of("payload", "argument with spaces"), workspace,
                Map.of("HGSDLC_TEST_SUPERVISOR_SCENARIO", scenario), 0, null, ticket.stderrPath(), false);
    }

    private void open(Path executable) throws Exception {
        open(executable, ignored -> {});
    }

    private void open(Path executable, Consumer<String> quarantine) throws Exception {
        var mapper = new ObjectMapper();
        ticket = new LaunchTicket(UUID.randomUUID(), "worker-test", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), workspace, null, workspace.resolve("stderr.txt"));
        var tickets = new LaunchTicketStore(workspace.resolve("tickets"), ticket.instanceId(), ticket.workerId(), mapper);
        tickets.persist(ticket);
        controlRoot = Files.createTempDirectory(Path.of("/tmp"), "hg-test-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        launcher = LinuxSubreaperProcessLauncher.open(executable, controlRoot, tickets, mapper, quarantine);
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
