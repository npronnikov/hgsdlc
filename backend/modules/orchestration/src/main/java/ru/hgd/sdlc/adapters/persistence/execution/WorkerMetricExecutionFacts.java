package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerMetricBindings.Owner;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerRecoveryConfirmation;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerRecoveryProblem;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Execution owner's read and transactional admission facts for analytics. */
@Component
public class WorkerMetricExecutionFacts {
    private final WorkerSettingQueries settings;
    private final WorkerRegistryRepository registry;
    private final WorkerMetricOwnerFence fence;

    public WorkerMetricExecutionFacts(WorkerSettingQueries settings, WorkerRegistryRepository registry, JdbcTemplate jdbc) {
        this.settings = settings;
        this.registry = registry;
        this.fence = new WorkerMetricOwnerFence(jdbc);
    }

    public Optional<Long> readRevision() {
        return settings.findById(WorkerExecutionSettings.REVISION_KEY).map(WorkerExecutionSettings::requireValidRevision);
    }

    public Duration heartbeatTimeout() {
        return WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
    }

    public Optional<Instant> lockSampleOwner(Owner owner) {
        return fence.lockReadyOrDraining(owner, heartbeatTimeout());
    }

    public String legacyHistoryOwner() {
        return WorkerRegistryRepository.LEGACY_HISTORY_OWNER;
    }

    public Worker withRecovery(Worker worker) {
        var identity = new Identity(worker.workerId(), worker.incarnationId());
        return registry.findRecovery(identity, heartbeatTimeout()).map(recovery -> {
            var problem = recovery.problem();
            var confirmations = recovery.confirmations().stream().map(value -> new WorkerRecoveryConfirmation(
                    value.predecessorIncarnationId(), value.volumeId(), value.comment(), value.actorName(),
                    value.confirmedAt())).toList();
            var recoveryProblem = problem == null || !"STARTING".equals(worker.state()) ? null
                    : new WorkerRecoveryProblem(problem.code().name(), problem.volumeId(), problem.predecessors(),
                            recovery.heartbeatFresh() ? problem.confirmablePredecessors().stream()
                                    .filter(id -> confirmations.stream().noneMatch(value -> value.predecessorIncarnationId().equals(id)
                                            && value.volumeId().equals(problem.volumeId())))
                                    .collect(Collectors.toUnmodifiableSet()) : Set.of());
            return new Worker(worker.workerId(), worker.incarnationId(), worker.online(), worker.state(),
                    worker.shutdownState(), worker.workspaceRoot(), worker.settingsAppliedRevision(),
                    worker.lastHeartbeatAt(), worker.scheduleLeader(), recoveryProblem, confirmations);
        }).orElse(worker);
    }
}
