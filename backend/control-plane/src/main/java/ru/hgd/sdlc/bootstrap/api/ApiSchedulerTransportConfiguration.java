package ru.hgd.sdlc.bootstrap.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.internal.scheduler.HttpSchedulerWorkerDelivery;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerHttpProtocol;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.scheduling.JournaledScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;

@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${hgsdlc.application.role:standalone}' == 'api' && ${hgsdlc.scheduler.enabled:false}")
public class ApiSchedulerTransportConfiguration {
    @Bean
    HttpSchedulerWorkerDelivery schedulerWorkerDelivery(WorkerRouteDirectory routes,
            @Value("${hgsdlc.scheduler.internal-port:8081}") int port,
            @Value("${hgsdlc.scheduler.transport-key:${runtime.external-gate.secret-store-encryption-key:}}") String key) {
        return new HttpSchedulerWorkerDelivery(routes, new SchedulerHttpProtocol(key), port);
    }

    @Bean
    ScheduledRunWake scheduledRunWake(RunWorkerQueueRepository queue, HttpSchedulerWorkerDelivery transport,
            SchedulerInvocationJournal journal, PlatformTransactionManager transactions) {
        return new JournaledScheduledRunWake(queue, transport, transport, journal, transactions);
    }
}
