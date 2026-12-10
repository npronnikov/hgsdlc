package ru.hgd.sdlc.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;

import java.io.IOException;
import java.time.Duration;

final class WorkerRuntimeLifecycle implements ApplicationRunner {
    static final Duration PROCESS_STOP_TIMEOUT = Duration.ofSeconds(15);
    private static final Logger log = LoggerFactory.getLogger(WorkerRuntimeLifecycle.class);

    private final WorkerRegistrationSession registration;
    private final WorkerRunProcesses processes;
    private final OwnedRunStartupRecovery recovery;
    private final WorkerRegistryRepository registry;
    private final WorkerExecutionSettings settings;
    private final WorkerSettingsApplier applier;
    private boolean starting;
    private volatile boolean registered;
    private volatile boolean ready;
    private volatile boolean draining;
    private boolean shutdownComplete;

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
        if (draining) {
            return;
        }
        var identity = registration.identity();
        if (processes.requiresPreviousWriterProof()) {
            var previous = registry.findByWorkerId(identity.workerId()).orElse(null);
            if (previous != null && !previous.registration().identity().equals(identity)) {
                // Preserve an incumbent even if the first S5 boot cannot get proof.
                processes.rememberPredecessor(previous.registration().identity().incarnationId(),
                        previous.state() != State.STARTING);
            }
            processes.recordPreparingGeneration();
            processes.onQuarantine(() -> registry.quarantine(identity));
        }
        registration.registerStarting();
        if (!processes.requiresPreviousWriterProof()) {
            processes.recoverPreviousLaunches(PROCESS_STOP_TIMEOUT);
        }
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
        if (!starting || processes.isQuarantined() || !recoverWriterGeneration()) {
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
            ready = true;
        }
    }

    private boolean recoverWriterGeneration() {
        if (!processes.requiresPreviousWriterProof() || processes.previousWritersGone()) {
            return true;
        }
        try {
            return processes.tryRecoverPreviousLaunches(PROCESS_STOP_TIMEOUT);
        } catch (IOException failure) {
            log.warn("Worker {} is waiting for previous writer evidence ({})", registration.identity().workerId(),
                    failure.getClass().getSimpleName());
            return false;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    boolean isReadyForTraffic() {
        return !draining && (!processes.requiresPreviousWriterProof() || ready && !processes.isQuarantined());
    }

    @EventListener(ContextClosedEvent.class)
    void beginDrain() {
        beginDrain(PROCESS_STOP_TIMEOUT);
    }

    synchronized boolean beginDrain(Duration timeout) {
        if (draining) {
            return shutdownComplete;
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        Duration halfBudget = timeout.dividedBy(2);
        Duration stopBudget = halfBudget.compareTo(PROCESS_STOP_TIMEOUT) < 0 ? halfBudget : PROCESS_STOP_TIMEOUT;
        draining = true;
        starting = false;
        registered = false;
        ready = false;
        var activities = processes.activities();
        activities.beginDrain();
        boolean registrationStopped = false;
        try {
            registration.beginShutdown();
            registrationStopped = true;
            if (processes.previousWritersGone()) {
                activities.awaitWorkerWriters(remaining(deadline - stopBudget.toNanos()));
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            log.warn("Worker {} could not publish shutdown ({})", registration.identity().workerId(),
                    failure.getClass().getSimpleName());
        } finally {
            processes.closeWorkerAdmission();
            try {
                if (processes.finishWorkerShutdown(remaining(deadline)) && registrationStopped) {
                    recovery.reconcileAfterShutdown(registration.identity());
                    shutdownComplete = true;
                }
            } catch (IOException | RuntimeException failure) {
                log.warn("Worker {} could not confirm clean shutdown ({})", registration.identity().workerId(),
                        failure.getClass().getSimpleName());
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }
        return shutdownComplete;
    }

    private static Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(0L, deadline - System.nanoTime()));
    }
}
