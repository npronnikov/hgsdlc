package ru.hgd.sdlc.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.event.ModelCatalogRefreshQueued;
import ru.hgd.sdlc.application.execution.exception.AcpModelProbeException;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Claim;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Outcome;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.RefreshReason;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class WorkerModelDiscovery implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WorkerModelDiscovery.class);

    private final WorkerRegistrationSession session;
    private final SettingsRepository settings;
    private final RuntimeModelSelection selections;
    private final WorkerModelCatalogStore store;
    private final AcpModelCatalogProbe probe;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name(SystemJobs.WORKER_MODEL_DISCOVERY.executor()).factory());
    private final AtomicBoolean demandQueued = new AtomicBoolean();

    WorkerModelDiscovery(WorkerRegistrationSession session, SettingsRepository settings, RuntimeModelSelection selections,
            WorkerModelCatalogStore store, AcpModelCatalogProbe probe) {
        this.session = session;
        this.settings = settings;
        this.selections = selections;
        this.store = store;
        this.probe = probe;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        executor.scheduleWithFixedDelay(JobRegistry.monitor(SystemJobs.WORKER_MODEL_DISCOVERY, this::checkDue),
                0, SystemJobs.MODEL_DISCOVERY_INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
    }

    @TransactionalEventListener
    void wakeAfterCommit(ModelCatalogRefreshQueued event) {
        wake();
    }

    void wake() {
        if (!demandQueued.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                demandQueued.set(false);
                try {
                    processRequests();
                } catch (RuntimeException failure) {
                    log.warn("Worker could not process model refresh requests", failure);
                }
            });
        } catch (RejectedExecutionException closed) {
            demandQueued.set(false);
        }
    }

    private void checkDue() {
        if (session.acceptsWork()) {
            Duration heartbeatTimeout = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
            for (var agent : CodingAgents.SUPPORTED) {
                store.requestCheck(selections.forAgent(agent), RefreshReason.DUE, heartbeatTimeout);
            }
        }
        wake();
    }

    private void processRequests() {
        if (!session.acceptsWork()) {
            return;
        }
        Duration heartbeatTimeout = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
        var current = selections.current();
        store.claim(current, session.identity(), heartbeatTimeout).ifPresent(claim -> run(claim, heartbeatTimeout));
        for (var agent : CodingAgents.SUPPORTED) {
            if (!agent.equals(current.codingAgent()) && session.acceptsWork()) {
                store.claim(selections.forAgent(agent), session.identity(), heartbeatTimeout)
                        .ifPresent(claim -> run(claim, heartbeatTimeout));
            }
        }
    }

    private void run(Claim claim, Duration heartbeatTimeout) {
        List<AcpModelInfo> models = List.of();
        Outcome outcome;
        String errorCode = null;
        try {
            models = probe.probeModels(claim.selection().codingAgent()).stream()
                    .filter(model -> model != null && model.modelId() != null && !model.modelId().isBlank())
                    .toList();
            outcome = models.isEmpty() ? Outcome.FAILED : Outcome.PUBLISH;
            if (models.isEmpty()) {
                errorCode = AcpModelProbeException.Reason.NO_MODELS.name();
            }
        } catch (AcpModelProbeException failure) {
            outcome = Outcome.FAILED;
            errorCode = failure.reason().name();
        } catch (AcpProcessLimitReachedException busy) {
            outcome = Outcome.BUSY;
        } catch (RuntimeException failure) {
            outcome = Outcome.FAILED;
        }
        if (session.acceptsWork()) {
            store.finish(claim, outcome, models, heartbeatTimeout, errorCode);
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
