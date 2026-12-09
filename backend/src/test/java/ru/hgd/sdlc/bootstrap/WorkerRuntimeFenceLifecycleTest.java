package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkerRuntimeFenceLifecycleTest {
    @Test
    void localDrainClosesAdmissionOnceBeforeSpringShutdown() throws Exception {
        var registration = mock(WorkerRegistrationSession.class);
        var processes = mock(WorkerRunProcesses.class);
        var lifecycle = new WorkerRuntimeLifecycle(registration, processes, mock(OwnedRunStartupRecovery.class),
                mock(WorkerRegistryRepository.class), mock(WorkerExecutionSettings.class), mock(WorkerSettingsApplier.class));

        assertTrue(lifecycle.isReadyForTraffic());
        lifecycle.beginDrain(Duration.ofSeconds(120));
        assertFalse(lifecycle.isReadyForTraffic());
        lifecycle.beginDrain();
        lifecycle.run(null);

        var stop = inOrder(processes, registration);
        stop.verify(processes).closeWorkerAdmission();
        stop.verify(registration).beginShutdown();
        stop.verify(processes).finishWorkerShutdown(Duration.ofSeconds(120));
        verify(processes).finishWorkerShutdown(any());
        verify(registration, never()).registerStarting();
    }

    @Test
    void waitsInStartingBeforeRecoveryWhenPredecessorIsUnproven() throws Exception {
        var identity = new Identity("linux-worker", UUID.randomUUID());
        var registration = mock(WorkerRegistrationSession.class);
        var processes = mock(WorkerRunProcesses.class);
        var recovery = mock(OwnedRunStartupRecovery.class);
        var registry = mock(WorkerRegistryRepository.class);
        var settings = mock(WorkerExecutionSettings.class);
        var applier = mock(WorkerSettingsApplier.class);
        when(registration.identity()).thenReturn(identity);
        when(processes.requiresPreviousWriterProof()).thenReturn(true);
        when(processes.tryRecoverPreviousLaunches(any())).thenReturn(false, true);
        when(settings.revision()).thenReturn(OptionalLong.of(0));
        var row = mock(WorkerRegistryRepository.Entry.class);
        var configuration = mock(WorkerRegistryRepository.Registration.class);
        when(configuration.identity()).thenReturn(identity);
        when(row.registration()).thenReturn(configuration);
        when(registry.findByWorkerId(identity.workerId())).thenReturn(Optional.of(row));
        when(registration.publishReady(eq(0L), any())).thenAnswer(call -> {
            Predicate<Identity> reconcile = call.getArgument(1);
            return reconcile.test(identity);
        });
        when(recovery.reconcileBeforeReady(identity)).thenReturn(true);
        var lifecycle = new WorkerRuntimeLifecycle(registration, processes, recovery, registry, settings, applier);

        lifecycle.run(null);

        verify(registration).registerStarting();
        verify(registration, never()).publishReady(eq(0L), any());
        verifyNoInteractions(recovery);
        assertFalse(lifecycle.isReadyForTraffic());

        lifecycle.refreshSettings();

        verify(recovery).reconcileBeforeReady(identity);
        assertTrue(lifecycle.isReadyForTraffic());
        when(processes.isQuarantined()).thenReturn(true);
        assertFalse(lifecycle.isReadyForTraffic());
    }
}
