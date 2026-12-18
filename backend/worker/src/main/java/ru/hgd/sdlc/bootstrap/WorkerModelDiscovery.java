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
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Claim;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Outcome;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

final class WorkerModelDiscovery implements WorkerModelCatalogRefresh, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WorkerModelDiscovery.class);

    private final WorkerRegistrationSession session;
    private final WorkerSettingQueries settings;
    private final RuntimeModelSelection selections;
    private final WorkerModelCatalogStore store;
    private final AcpModelCatalogProbe probe;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("worker-model-discovery").factory());
    private final AtomicBoolean demandQueued = new AtomicBoolean();

    WorkerModelDiscovery(WorkerRegistrationSession session, WorkerSettingQueries settings, RuntimeModelSelection selections,
            WorkerModelCatalogStore store, AcpModelCatalogProbe probe) {
        this.session = session;
        this.settings = settings;
        this.selections = selections;
        this.store = store;
        this.probe = probe;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        wake();
    }

    @Override
    public boolean refresh(Selection selection, UUID checkId) {
        if (!session.acceptsWork()) {
            return false;
        }
        Duration heartbeatTimeout = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
        var claim = store.claim(selection, session.identity(), heartbeatTimeout, checkId);
        if (claim.isPresent()) {
            return run(claim.orElseThrow(), heartbeatTimeout) != Outcome.BUSY;
        }
        return switch (store.checkStatus(selection, checkId, heartbeatTimeout).state()) {
            case QUEUED, WAITING_FOR_WORKER, WAITING_FOR_SETTINGS -> false;
            default -> true;
        };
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

    private Outcome run(Claim claim, Duration heartbeatTimeout) {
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
        return outcome;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
