package ru.hgd.sdlc.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.ExecutionSettingsRevisions;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;

final class WorkerSettingsApplier {
    private static final Logger log = LoggerFactory.getLogger(WorkerSettingsApplier.class);

    private final ExecutionSettingsRevisions revisions;
    private final WorkerRegistrationSession registration;
    private final WorkerRegistryRepository registry;
    private final ApplicationEventPublisher listeners;
    private long appliedRevision = -1;

    WorkerSettingsApplier(ExecutionSettingsRevisions revisions, WorkerRegistrationSession registration,
            WorkerRegistryRepository registry, ApplicationEventPublisher listeners) {
        this.revisions = revisions;
        this.registration = registration;
        this.registry = registry;
        this.listeners = listeners;
    }

    synchronized void refresh() {
        long attempted = -1;
        try {
            var changed = revisions.readAfter(appliedRevision);
            if (changed.isEmpty()) {
                return;
            }
            var snapshot = changed.orElseThrow();
            attempted = snapshot.revision();
            var values = snapshot.values();
            var limits = new AcpCapacityLimits(values.acpMaxLiveProcesses(), values.assistantMaxSessions(),
                    values.benchmarkMaxSessions());
            // Synchronous delivery runs the existing settings listeners before the durable acknowledgement.
            listeners.publishEvent(new RuntimeSettingsUpdatedEvent(true, limits));
            if (registration.acknowledgeSettings(attempted, limits.total())) {
                appliedRevision = attempted;
            }
        } catch (RuntimeException failure) {
            log.warn("Execution settings apply deferred for worker {} ({})",
                    registration.identity().workerId(), failure.getClass().getSimpleName());
            if (attempted >= 0) {
                registry.recordSettingsApplyFailure(registration.identity(), attempted);
            }
        }
    }
}
