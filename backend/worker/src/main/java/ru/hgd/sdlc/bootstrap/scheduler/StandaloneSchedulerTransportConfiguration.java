package ru.hgd.sdlc.bootstrap.scheduler;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.scheduling.JournaledScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.LocalSchedulerWorkerDelivery;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;

@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${hgsdlc.application.role:standalone}' == 'standalone' && ${hgsdlc.scheduler.enabled:false}")
public class StandaloneSchedulerTransportConfiguration {
    @Bean
    LocalSchedulerWorkerDelivery schedulerWorkerDelivery(ObjectProvider<WorkerSchedulerReceiver> receiver,
            PlatformTransactionManager transactions) {
        return new LocalSchedulerWorkerDelivery(receiver::getObject, transactions);
    }

    @Bean
    ScheduledRunWake scheduledRunWake(RunWorkerQueueRepository queue, LocalSchedulerWorkerDelivery transport,
            SchedulerInvocationJournal journal, PlatformTransactionManager transactions) {
        return new JournaledScheduledRunWake(queue, transport, transport, journal, transactions);
    }
}
