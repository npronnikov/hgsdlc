package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.serverstate.WorkerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

@Configuration(proxyBeanMethods = false)
class WorkerMetricSampleRepositoryConfiguration {
    @Bean
    @Conditional(WorkerExecutionMode.V2Schema.class)
    ServerMetricSampleRepository workerMetricSampleRepository(JdbcTemplate jdbc,
            ObjectProvider<WorkerRegistrationSession> workers, SystemSettingStore settings,
            ObjectProvider<WorkerScheduleLeadership> leaders) {
        return new WorkerMetricSampleRepositoryImpl(jdbc, () -> {
            var worker = workers.getIfAvailable();
            return worker == null ? null : worker.identity();
        }, () -> WorkerScheduleTimers.heartbeatStaleAfter(settings::findSetting), () -> {
            var leader = leaders.getIfAvailable();
            return leader != null && leader.lockCurrentLeader();
        });
    }
}
