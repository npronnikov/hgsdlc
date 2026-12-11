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
import ru.hgd.sdlc.application.execution.service.WorkerRunRecovery;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;

import java.io.IOException;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.function.Supplier;

final class WorkerRuntimeLifecycle implements ApplicationRunner, WorkerWriterFenceReadiness {
    static final Duration PROCESS_STOP_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration OPERATOR_SHUTDOWN_BUDGET = PROCESS_STOP_TIMEOUT.multipliedBy(2);
    private static final Logger log = LoggerFactory.getLogger(WorkerRuntimeLifecycle.class);

    private final WorkerRegistrationSession registration;
    private final WorkerRunProcesses processes;
    private final WorkerRunRecovery recovery;
    private final WorkerRegistryRepository registry;
    private final Supplier<OptionalLong> settingsRevision;
    private final Runnable applySettings;
    private final WorkerShutdownWork shutdownWork;
    private boolean starting;
    private volatile boolean registered;
    private volatile boolean ready;
    private volatile boolean draining;
    private volatile boolean operatorStopping;
    private boolean shutdownComplete;

    WorkerRuntimeLifecycle(WorkerRegistrationSession registration, WorkerRunProcesses processes,
            WorkerRunRecovery recovery, WorkerRegistryRepository registry, Supplier<OptionalLong> settingsRevision,
            Runnable applySettings, WorkerShutdownWork shutdownWork) {
        this.registration = registration;
        this.processes = processes;
        this.recovery = recovery;
        this.registry = registry;
        this.settingsRevision = settingsRevision;
        this.applySettings = applySettings;
        this.shutdownWork = shutdownWork;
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
        if (registered && !operatorStopping) {
            applySettings.run();
            publishReadyIfSettingsApplied();
        }
    }

    synchronized void publishReadyIfSettingsApplied() {
        if (!starting || processes.isQuarantined()
                || registry.findOperatorShutdown(registration.identity()).isPresent() || !recoverWriterGeneration()) {
            return;
        }
        var desired = settingsRevision.get();
        var identity = registration.identity();
        var current = registry.findByWorkerId(identity.workerId()).orElse(null);
        if (desired.isPresent() && current != null && current.registration().identity().equals(identity)
                && current.settingsAppliedRevision() == desired.getAsLong()
                && registration.publishReady(desired.getAsLong(), worker -> recovery.reconcileBeforeReady(worker)
                        && settingsRevision.get().equals(desired))) {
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

    @Override
    public boolean isReadyForTraffic() {
        return !draining && (!processes.requiresPreviousWriterProof() || ready && !processes.isQuarantined());
    }

    @Override
    public boolean isOperatorStopping() {
        return operatorStopping;
    }

    void pollOperatorShutdown() {
        if (registered) {
            advanceOperatorShutdown(OPERATOR_SHUTDOWN_BUDGET);
        }
    }

    private synchronized boolean advanceOperatorShutdown(Duration timeout) {
        if (shutdownComplete || !registered || processes.isQuarantined()
                || timeout.compareTo(PROCESS_STOP_TIMEOUT) < 0) {
            return shutdownComplete;
        }
        var identity = registration.identity();
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            var request = registry.findOperatorShutdown(identity).orElse(null);
            if (request == null) {
                return false;
            }
            if (!request.completed()) {
                if (!operatorStopping) {
                    if (!recoverWriterGeneration() || !registration.beginOperatorShutdown()) {
                        return false;
                    }
                    operatorStopping = true;
                    draining = true;
                    starting = false;
                    ready = false;
                    processes.activities().beginDrain();
                }
                if (!shutdownWork.stopRemainingWork(identity, request.requestedBy(), remaining(deadline))
                        || remaining(deadline).compareTo(PROCESS_STOP_TIMEOUT) < 0) {
                    return false;
                }
                processes.activities().closeAdmission();
                if (!processes.confirmWorkerShutdown(PROCESS_STOP_TIMEOUT) || !shutdownWork.completeWhenIdle(identity)) {
                    return false;
                }
            }
            registration.finishOperatorShutdown();
            registered = false;
            shutdownComplete = true;
            return true;
        } catch (IOException | RuntimeException failure) {
            log.warn("Worker {} could not advance operator shutdown ({})", identity.workerId(),
                    failure.getClass().getSimpleName());
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    @EventListener(ContextClosedEvent.class)
    void beginDrain() {
        if (operatorStopping || hasOperatorRequest()) {
            beginDrain(OPERATOR_SHUTDOWN_BUDGET);
        } else if (!beginDrain(PROCESS_STOP_TIMEOUT) && hasOperatorRequest()) {
            beginDrain(OPERATOR_SHUTDOWN_BUDGET);
        }
    }

    boolean beginDrain(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (this) {
            if (shutdownComplete) {
                return true;
            }
            if (!operatorStopping && !hasOperatorRequest()) {
                boolean platformFenced = beginPlatformShutdown();
                if (platformFenced || !hasOperatorRequest()) {
                    return beginPlatformDrain(remaining(deadline), platformFenced);
                }
            }
        }
        try {
            while (remaining(deadline).compareTo(PROCESS_STOP_TIMEOUT) >= 0) {
                if (advanceOperatorShutdown(remaining(deadline))) {
                    return true;
                }
                if (processes.isQuarantined() || Thread.currentThread().isInterrupted()) {
                    return false;
                }
                Thread.sleep(Math.min(100, remaining(deadline).toMillis()));
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    private boolean hasOperatorRequest() {
        try {
            return registered && registry.findOperatorShutdown(registration.identity()).isPresent();
        } catch (RuntimeException failure) {
            log.warn("Could not read the worker shutdown request ({})", failure.getClass().getSimpleName());
            return false;
        }
    }

    private boolean beginPlatformShutdown() {
        try {
            return registration.beginShutdown();
        } catch (RuntimeException failure) {
            log.warn("Worker {} could not publish shutdown ({})", registration.identity().workerId(),
                    failure.getClass().getSimpleName());
            return false;
        }
    }

    private boolean beginPlatformDrain(Duration timeout, boolean platformFenced) {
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
        try {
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
                if (processes.finishWorkerShutdown(remaining(deadline)) && platformFenced) {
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
