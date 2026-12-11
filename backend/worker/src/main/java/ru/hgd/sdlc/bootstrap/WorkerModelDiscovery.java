package ru.hgd.sdlc.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Claim;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Outcome;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.settings.ExecutionModelProfiles;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

final class WorkerModelDiscovery implements InitializingBean, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WorkerModelDiscovery.class);

    private final WorkerRegistrationSession session;
    private final SettingsRepository settings;
    private final ExecutionModelProfiles profiles;
    private final WorkerModelCatalogStore store;
    private final Function<String, List<AcpModelInfo>> probe;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("worker-model-discovery").factory());

    WorkerModelDiscovery(WorkerRegistrationSession session, SettingsRepository settings, ExecutionModelProfiles profiles,
            WorkerModelCatalogStore store, Function<String, List<AcpModelInfo>> probe) {
        this.session = session;
        this.settings = settings;
        this.profiles = profiles;
        this.store = store;
        this.probe = probe;
    }

    @Override
    public void afterPropertiesSet() {
        executor.scheduleWithFixedDelay(this::poll, 0, 1, TimeUnit.SECONDS);
    }

    private void poll() {
        if (!session.acceptsWork()) {
            return;
        }
        try {
            Duration heartbeatTimeout = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
            for (var selection : profiles.current()) {
                var claim = store.claim(selection, session.identity(), heartbeatTimeout);
                if (claim.isPresent()) {
                    run(claim.orElseThrow(), heartbeatTimeout);
                    return;
                }
            }
        } catch (RuntimeException failure) {
            log.debug("Worker model refresh deferred ({})", failure.getClass().getSimpleName());
        }
    }

    private void run(Claim claim, Duration heartbeatTimeout) {
        List<AcpModelInfo> models = List.of();
        Outcome outcome;
        try {
            models = probe.apply(claim.selection().profile().codingAgent()).stream()
                    .filter(model -> model != null && model.modelId() != null && !model.modelId().isBlank())
                    .toList();
            outcome = models.isEmpty() ? Outcome.FAILED : Outcome.PUBLISH;
        } catch (AcpProcessLimitReachedException busy) {
            outcome = Outcome.BUSY;
        } catch (RuntimeException failure) {
            outcome = Outcome.FAILED;
        }
        if (session.acceptsWork()) {
            store.finish(claim, outcome, models, heartbeatTimeout);
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
