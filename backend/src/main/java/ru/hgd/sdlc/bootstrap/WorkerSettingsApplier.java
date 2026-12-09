package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    private final ObjectMapper mapper;
    private long appliedRevision = -1;

    WorkerSettingsApplier(ExecutionSettingsRevisions revisions, WorkerRegistrationSession registration,
            WorkerRegistryRepository registry, ApplicationEventPublisher listeners, ObjectMapper mapper) {
        this.revisions = revisions;
        this.registration = registration;
        this.registry = registry;
        this.listeners = listeners;
        this.mapper = mapper;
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
            requireSupportedProfile(snapshot.profiles());
            var values = snapshot.values();
            var limits = new AcpCapacityLimits(values.acpMaxLiveProcesses(), values.assistantMaxSessions(),
                    values.benchmarkMaxSessions());
            // Synchronous delivery runs the existing settings listeners before the durable acknowledgement.
            listeners.publishEvent(new RuntimeSettingsUpdatedEvent(true, limits));
            if (registration.acknowledgeSettings(attempted, limits.total())) {
                appliedRevision = attempted;
            }
        } catch (RuntimeException failure) {
            if (failure instanceof ExecutionSettingsRevisions.UnreadableSnapshot unreadable) {
                attempted = unreadable.revision();
            }
            log.warn("Execution settings apply deferred for worker {} ({})",
                    registration.identity().workerId(), failure.getClass().getSimpleName());
            if (attempted >= 0) {
                registry.recordSettingsApplyFailure(registration.identity(), attempted);
            }
        }
    }

    private void requireSupportedProfile(String manifest) {
        // Development schemas can use the configured profile until deployment supplies a manifest.
        if (manifest == null) {
            return;
        }
        try {
            var root = mapper.readTree(manifest);
            if (root == null || !root.isObject() || !root.path("schema_version").isIntegralNumber()
                    || !root.path("schema_version").canConvertToInt() || root.path("schema_version").intValue() != 1) {
                throw new IllegalStateException("Unsupported execution profile manifest");
            }
            var profile = root.path("profiles").path(registration.executionProfileKey());
            var revision = profile.path("profile_revision");
            if (!profile.isObject() || revision.asText("").isBlank()) {
                throw new IllegalStateException("Configured execution profile is missing from the manifest");
            }
        } catch (JsonProcessingException malformed) {
            throw new IllegalStateException("Malformed execution profile manifest");
        }
    }
}
