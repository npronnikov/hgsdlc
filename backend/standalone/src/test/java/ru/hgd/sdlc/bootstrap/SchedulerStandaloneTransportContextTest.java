package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDelivery;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.bootstrap.scheduler.StandaloneSchedulerTransportConfiguration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SchedulerStandaloneTransportContextTest {
    @Test
    void calendarWakeAndWorkerReceiverComposeWithoutCircularDependency() {
        new ApplicationContextRunner()
                .withUserConfiguration(StandaloneSchedulerTransportConfiguration.class, HandlerFixture.class)
                .withPropertyValues("hgsdlc.application.role=standalone", "hgsdlc.scheduler.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(ScheduledRunWake.class)
                            .hasSingleBean(SchedulerWorkerDelivery.class)
                            .hasSingleBean(SchedulerInvocationExecutor.class)
                            .hasSingleBean(WorkerSchedulerReceiver.class);
                    assertThat(context.getBean(SchedulerWorkerDelivery.class).readyIncarnation("worker_solo")).isEmpty();
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class HandlerFixture {
        @Bean
        RunWorkerQueueRepository queue() {
            return mock(RunWorkerQueueRepository.class);
        }

        @Bean
        SchedulerInvocationJournal journal() {
            return mock(SchedulerInvocationJournal.class);
        }

        @Bean
        PlatformTransactionManager transactions() {
            return mock(PlatformTransactionManager.class);
        }

        @Bean
        ScheduledJobHandler calendarHandler(ScheduledRunWake wake) {
            return mock(ScheduledJobHandler.class);
        }

        @Bean
        SchedulerInvocationExecutor executor(ScheduledJobHandler handler) {
            return mock(SchedulerInvocationExecutor.class);
        }

        @Bean
        WorkerSchedulerReceiver receiver(SchedulerInvocationExecutor executor) {
            return mock(WorkerSchedulerReceiver.class);
        }
    }
}
