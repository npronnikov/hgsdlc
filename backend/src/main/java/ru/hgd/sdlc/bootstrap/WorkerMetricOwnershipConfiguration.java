package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerMetricOwnership;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})
class WorkerMetricOwnershipConfiguration {
    @Bean
    LocalWorkerMetricOwnership localWorkerMetricOwnership(ObjectProvider<WorkerRegistrationSession> workers,
            ObjectProvider<WorkerScheduleLeadership> leaders) {
        return new LocalWorkerMetricOwnership() {
            @Override
            public Identity identity() {
                var worker = workers.getIfAvailable();
                return worker == null ? null : worker.identity();
            }

            @Override
            public boolean lockRetentionLeader() {
                var leader = leaders.getIfAvailable();
                return leader != null && leader.lockCurrentLeader();
            }
        };
    }
}
