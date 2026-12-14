package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.serverstate.ServerMetricSampleJpaRepository;
import ru.hgd.sdlc.adapters.persistence.serverstate.ServerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.serverstate.WorkerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerMetricOwnership;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

class ServerMetricPersistenceConfiguration {
    @Bean
    @Conditional(WorkerExecutionMode.PreviousSchema.class)
    public ServerMetricSampleRepository serverMetricSampleRepository(
            ServerMetricSampleJpaRepository serverMetricSampleRepository
    ) {
        return new ServerMetricSampleRepositoryImpl(serverMetricSampleRepository);
    }

    @Bean
    @Conditional(WorkerExecutionMode.V2Schema.class)
    ServerMetricSampleRepository workerMetricSampleRepository(JdbcTemplate jdbc, SettingsRepository settings,
            ObjectProvider<LocalWorkerMetricOwnership> owners, WorkerRegistryRepository workers,
            @Value("${hgsdlc.worker.operator-recovery-enabled:false}") boolean recoveryEnabled) {
        return new WorkerMetricSampleRepositoryImpl(jdbc, () -> {
            var owner = owners.getIfAvailable();
            return owner == null ? null : owner.identity();
        }, () -> WorkerScheduleTimers.heartbeatStaleAfter(settings::findById), () -> {
            var owner = owners.getIfAvailable();
            return owner != null && owner.lockRetentionLeader();
        }, recoveryEnabled ? workers : null);
    }
}
