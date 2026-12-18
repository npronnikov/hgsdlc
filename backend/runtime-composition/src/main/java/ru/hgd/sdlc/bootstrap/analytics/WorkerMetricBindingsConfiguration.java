package ru.hgd.sdlc.bootstrap.analytics;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerMetricExecutionFacts;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.ExecutionSettingsRevisionQuery;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerMetricOwnership;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerMetricBindings;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Composes execution-owner facts with analytics and the role's local worker. */
@Import(WorkerMetricExecutionFacts.class)
public class WorkerMetricBindingsConfiguration {
    @Bean
    ExecutionSettingsRevisionQuery executionSettingsRevisionQuery(WorkerMetricExecutionFacts facts) {
        return facts::readRevision;
    }

    @Bean
    WorkerMetricBindings workerMetricBindings(Environment environment, WorkerMetricExecutionFacts facts,
            ObjectProvider<LocalWorkerMetricOwnership> owners,
            @Value("${hgsdlc.worker.operator-recovery-enabled:false}") boolean recoveryEnabled) {
        return new WorkerMetricBindings() {
            @Override public boolean workerScoped() { return WorkerExecutionMode.from(environment).schemaV2(); }

            @Override public Optional<Owner> localOwner() {
                return Optional.ofNullable(owners.getIfAvailable()).map(LocalWorkerMetricOwnership::identity)
                        .map(identity -> new Owner(identity.workerId(), identity.incarnationId()));
            }

            @Override public Duration heartbeatTimeout() { return facts.heartbeatTimeout(); }

            @Override public Optional<Instant> lockSampleOwner(Owner owner) { return facts.lockSampleOwner(owner); }

            @Override public boolean lockRetentionLeader() {
                var owner = owners.getIfAvailable();
                return owner != null && owner.lockRetentionLeader();
            }

            @Override public String legacyHistoryOwner() { return facts.legacyHistoryOwner(); }

            @Override public Worker withRecovery(Worker worker) {
                return recoveryEnabled ? facts.withRecovery(worker) : worker;
            }
        };
    }
}
