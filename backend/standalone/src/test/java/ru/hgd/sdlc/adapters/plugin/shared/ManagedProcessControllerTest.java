package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ManagedProcessControllerTest {
    @TempDir
    Path temp;

    @Test
    void ticketIsDurableBeforeSpawnAndSurvivesUnconfirmedStop() throws Exception {
        var ticket = ticket();
        var store = store(ticket);
        var backend = mock(ManagedProcessController.PlatformProcessGroups.class);
        var controller = new ManagedProcessController(store, backend);
        var request = request(ticket);
        var child = mock(Process.class);
        Duration timeout = Duration.ofSeconds(2);
        when(backend.spawn(eq(ticket), eq(request), any())).thenAnswer(call -> {
            assertEquals(List.of(ticket), store(ticket).readAll());
            return child;
        });
        when(backend.stopAndConfirm(ticket, timeout))
                .thenReturn(new ExitEvidence(false, "writers are still present"))
                .thenReturn(new ExitEvidence(true, ""));

        var started = controller.spawn(ticket, request);
        assertSame(child, started.process());
        assertEquals(ticket, started.ticket());
        Path file = temp.resolve("launches").resolve(ticket.launchId() + ".json");
        assertFalse(Files.readString(file).contains("test-credential"));
        assertFalse(controller.stopAndConfirm(ticket, timeout).groupExited());
        assertEquals(List.of(ticket), store(ticket).readAll());
        assertTrue(controller.stopAndConfirm(ticket, timeout).groupExited());
        assertTrue(store(ticket).readAll().isEmpty());
    }

    @Test
    void unknownSpawnOutcomeLeavesARecordAndCannotBeRetriedWithTheSameTicket() throws Exception {
        var ticket = ticket();
        var store = store(ticket);
        var backend = mock(ManagedProcessController.PlatformProcessGroups.class);
        var request = request(ticket);
        when(backend.spawn(eq(ticket), eq(request), any())).thenThrow(new IOException("spawn outcome unavailable"));
        var controller = new ManagedProcessController(store, backend);

        assertThrows(IOException.class, () -> controller.spawn(ticket, request));
        assertEquals(List.of(ticket), store(ticket).readAll());
        assertThrows(FileAlreadyExistsException.class, () -> controller.spawn(ticket, request));
    }

    @Test
    void stopCannotConfirmAnEmptyGroupWhileThatLaunchCanStillSpawn() throws Exception {
        var ticket = ticket();
        var store = store(ticket);
        var backend = mock(ManagedProcessController.PlatformProcessGroups.class);
        var controller = new ManagedProcessController(store, backend);
        var request = request(ticket);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(backend.spawn(eq(ticket), eq(request), any())).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return mock(Process.class);
        });
        when(backend.stopAndConfirm(eq(ticket), any(Duration.class))).thenReturn(new ExitEvidence(true, ""));

        try (var thread = Executors.newSingleThreadExecutor()) {
            var launch = thread.submit(() -> controller.spawn(ticket, request));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertFalse(controller.stopAndConfirm(ticket, Duration.ofMillis(30)).groupExited());
                verify(backend, never()).stopAndConfirm(eq(ticket), any(Duration.class));
                assertEquals(List.of(ticket), store.readAll());
            } finally {
                release.countDown();
            }
            launch.get(5, TimeUnit.SECONDS);
        }
        assertTrue(controller.stopAndConfirm(ticket, Duration.ofSeconds(1)).groupExited());
        assertTrue(store.readAll().isEmpty());
    }

    @Test
    void forgedOrMissingRecordCannotSignalAnyProcess() throws Exception {
        var ticket = ticket();
        var store = store(ticket);
        var backend = mock(ManagedProcessController.PlatformProcessGroups.class);
        var controller = new ManagedProcessController(store, backend);
        assertThrows(IOException.class, () -> controller.stopAndConfirm(ticket, Duration.ofSeconds(1)));

        store.persist(ticket);
        var forged = new LaunchTicket(ticket.instanceId(), ticket.workerId(), UUID.randomUUID(),
                ticket.runId(), ticket.launchId(), ticket.workingDirectory(), ticket.stdoutPath(), ticket.stderrPath());
        assertThrows(IOException.class, () -> controller.stopAndConfirm(forged, Duration.ofSeconds(1)));
        assertThrows(IOException.class, () -> new LaunchTicketStore(temp.resolve("launches"),
                ticket.instanceId(), "different-worker", new ObjectMapper()).readAll());
        verifyNoInteractions(backend);
    }

    @Test
    void legacyLauncherCannotRetireAnUnresolvedSupervisorTicket() throws Exception {
        var ticket = ticket();
        var store = store(ticket);
        store.persist(ticket);
        store.recordSupervisorStart(ticket, 123);
        var legacy = mock(ManagedProcessController.PlatformProcessGroups.class);
        var controller = new ManagedProcessController(store, legacy);

        assertFalse(controller.stopAndConfirm(ticket, Duration.ofSeconds(1)).groupExited());
        verify(legacy, never()).stopAndConfirm(any(), any());
        assertEquals(List.of(ticket), store.readAll());
        assertTrue(store.isSupervisorLaunch(ticket));
    }

    @Test
    void uncertainDirectorySyncBeforeSpawnRetiresOnlyTheTicketCreatedByThisCall() throws Exception {
        var ticket = ticket();
        var store = spy(store(ticket));
        doAnswer(call -> {
            call.callRealMethod();
            throw new LaunchTicketStore.LinkedPublicationException(new IOException("directory sync failed"));
        }).when(store).persist(ticket);
        var platform = mock(ManagedProcessController.PlatformProcessGroups.class);

        assertThrows(LaunchTicketStore.LinkedPublicationException.class,
                () -> new ManagedProcessController(store, platform).spawn(ticket, request(ticket)));
        assertTrue(store.readAll().isEmpty());
        verify(platform, never()).spawn(any(), any(), any());
    }

    @Test
    void retirementDoesNotRestartTheStopDeadlineAndKeepsConfirmedExitForTheRetry() throws Exception {
        var ticket = ticket();
        var store = spy(store(ticket));
        store.persist(ticket);
        var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
        when(platform.stopAndConfirm(eq(ticket), any(Duration.class))).thenAnswer(call -> {
            Thread.sleep(25);
            return ExitEvidence.treeReaped();
        });
        org.mockito.Mockito.doThrow(new java.nio.channels.ClosedByInterruptException())
                .doCallRealMethod().when(store).retire(ticket);
        var controller = new ManagedProcessController(store, platform);

        assertThrows(java.nio.channels.ClosedByInterruptException.class,
                () -> controller.stopAndConfirm(ticket, Duration.ofMillis(5)));
        assertTrue(Thread.interrupted());
        verify(store).retire(ticket);
        assertEquals(List.of(ticket), store.readAll());
        assertTrue(controller.stopAndConfirm(ticket, Duration.ofSeconds(1)).groupExited());
        verify(platform).stopAndConfirm(eq(ticket), any(Duration.class));
        assertTrue(store.readAll().isEmpty());
    }

    private LaunchTicket ticket() {
        return new LaunchTicket(UUID.randomUUID(), "worker-0", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                temp, temp.resolve("stdout.log"), null);
    }

    private LaunchTicketStore store(LaunchTicket ticket) throws IOException {
        return new LaunchTicketStore(temp.resolve("launches"), ticket.instanceId(), ticket.workerId(), new ObjectMapper());
    }

    private ProcessExecutionRequest request(LaunchTicket ticket) {
        return new ProcessExecutionRequest(ticket.runId(), List.of("git", "status"), ticket.workingDirectory(),
                Map.of("EXAMPLE_TOKEN", "test-credential"), 3, ticket.stdoutPath(), ticket.stderrPath(), true);
    }
}
