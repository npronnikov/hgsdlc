package ru.hgd.sdlc.bootstrap.analytics;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerMetricOwnerFence;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.ExecutionSettingsRevisionQuery;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerMetricOwnership;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerMetricBindings;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerRecoveryConfirmation;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerRecoveryProblem;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Runtime owns the Worker registration and execution-setting revision; analytics consumes only read/owner facts. */
public class WorkerMetricBindingsConfiguration {
    @Bean
    ExecutionSettingsRevisionQuery executionSettingsRevisionQuery(SettingsRepository settings) {
        return () -> settings.findById(WorkerExecutionSettings.REVISION_KEY).map(WorkerExecutionSettings::requireValidRevision);
    }

    @Bean
    WorkerMetricBindings workerMetricBindings(Environment environment, SettingsRepository settings, JdbcTemplate jdbc,
            ObjectProvider<LocalWorkerMetricOwnership> owners, WorkerRegistryRepository registry,
            @Value("${hgsdlc.worker.operator-recovery-enabled:false}") boolean recoveryEnabled) {
        var fence = new WorkerMetricOwnerFence(jdbc);
        return new WorkerMetricBindings() {
            @Override public boolean workerScoped() { return WorkerExecutionMode.from(environment).schemaV2(); }

            @Override public Optional<Owner> localOwner() {
                return Optional.ofNullable(owners.getIfAvailable()).map(LocalWorkerMetricOwnership::identity)
                        .map(identity -> new Owner(identity.workerId(), identity.incarnationId()));
            }

            @Override public Duration heartbeatTimeout() {
                return WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
            }

            @Override public Optional<Instant> lockSampleOwner(Owner owner) {
                return fence.lockReadyOrDraining(owner, heartbeatTimeout());
            }

            @Override public boolean lockRetentionLeader() {
                var owner = owners.getIfAvailable();
                return owner != null && owner.lockRetentionLeader();
            }

            @Override public String legacyHistoryOwner() { return WorkerRegistryRepository.LEGACY_HISTORY_OWNER; }

            @Override public Worker withRecovery(Worker worker) {
                if (!recoveryEnabled) return worker;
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
        };
    }
}
