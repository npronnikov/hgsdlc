package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;

import java.time.Duration;

final class WorkerRuntimeLifecycle implements ApplicationRunner {
    static final Duration PROCESS_STOP_TIMEOUT = Duration.ofSeconds(15);

    private final WorkerRegistrationSession registration;
    private final WorkerRunProcesses processes;
    private final OwnedRunStartupRecovery recovery;
    private final WorkerRegistryRepository registry;
    private final WorkerExecutionSettings settings;
    private final WorkerSettingsApplier applier;
    private boolean starting;
    private volatile boolean registered;

    WorkerRuntimeLifecycle(WorkerRegistrationSession registration, WorkerRunProcesses processes,
            OwnedRunStartupRecovery recovery, WorkerRegistryRepository registry, WorkerExecutionSettings settings,
            WorkerSettingsApplier applier) {
        this.registration = registration;
        this.processes = processes;
        this.recovery = recovery;
        this.registry = registry;
        this.settings = settings;
        this.applier = applier;
    }

    @Override
    public synchronized void run(ApplicationArguments args) throws Exception {
        registration.registerStarting();
        processes.recoverPreviousLaunches(PROCESS_STOP_TIMEOUT);
        starting = true;
        registered = true;
        refreshSettings();
    }

    void refreshSettings() {
        if (registered) {
            applier.refresh();
            publishReadyIfSettingsApplied();
        }
    }

    synchronized void publishReadyIfSettingsApplied() {
        if (!starting) {
            return;
        }
        var desired = settings.revision();
        var identity = registration.identity();
        var current = registry.findByWorkerId(identity.workerId()).orElse(null);
        if (desired.isPresent() && current != null && current.registration().identity().equals(identity)
                && current.settingsAppliedRevision() == desired.getAsLong()
                && registration.publishReady(desired.getAsLong(), worker -> recovery.reconcileBeforeReady(worker)
                        && settings.revision().equals(desired))) {
            starting = false;
        }
    }

    @EventListener(ContextClosedEvent.class)
    synchronized void beginDrain() {
        starting = false;
        registered = false;
        registration.beginShutdown();
    }
}
