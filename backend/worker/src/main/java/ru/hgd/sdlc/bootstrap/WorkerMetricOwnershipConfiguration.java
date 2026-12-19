package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries.WorkerIdentity;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerMetricOwnership;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
class WorkerMetricOwnershipConfiguration {
    @Bean
    LocalWorkerMetricOwnership localWorkerMetricOwnership(WorkerRegistrationSession worker) {
        return () -> {
            var identity = worker.identity();
            return new WorkerIdentity(identity.workerId(), identity.incarnationId());
        };
    }
}
