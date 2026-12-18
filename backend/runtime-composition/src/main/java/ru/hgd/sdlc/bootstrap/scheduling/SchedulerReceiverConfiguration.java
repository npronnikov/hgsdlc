package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerWorkerAdmissionAdapter;
import ru.hgd.sdlc.adapters.persistence.scheduling.JdbcSchedulerInvocationJournal;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDirectory;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;

import java.time.Duration;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "hgsdlc.scheduler.enabled", havingValue = "true")
public class SchedulerReceiverConfiguration {
    @Bean
    SchedulerWorkerDirectory schedulerWorkerDirectory(WorkerRegistryRepository registry) {
        return () -> registry.findRoutes().stream()
                .map(route -> new SchedulerWorkerDirectory.Worker(route.identity().workerId(),
                        route.identity().incarnationId(), route.state() == WorkerRegistryRepository.State.READY))
                .toList();
    }

    @Bean
    SchedulerTimingDefaults schedulerTimingDefaults() {
        return new SchedulerTimingDefaults(ExternalGateProperties.POLL_INTERVAL);
    }

    @Bean
    JdbcSchedulerInvocationJournal schedulerInvocationJournal(JdbcTemplate jdbc, PlatformTransactionManager transactions,
                                                             WorkerRegistryRepository registry) {
        return new JdbcSchedulerInvocationJournal(jdbc, transactions, new SchedulerWorkerAdmissionAdapter(registry));
    }

    @Bean(destroyMethod = "close")
    SchedulerInvocationExecutor schedulerInvocationExecutor(SchedulerInvocationJournal journal,
                                                           List<ScheduledJobHandler> handlers, Environment env) {
        if (env.getProperty("hgsdlc.scheduler.legacy-timers", Boolean.class, false)) {
            throw new IllegalStateException("Scheduler and legacy timers cannot be enabled together");
        }
        return new SchedulerInvocationExecutor(journal, handlers,
                env.getProperty("hgsdlc.scheduler.execution-lease", Duration.class, Duration.ofMinutes(1)),
                env.getProperty("hgsdlc.scheduler.execution-heartbeat", Duration.class, Duration.ofSeconds(10)),
                env.getProperty("hgsdlc.scheduler.receiver-threads", Integer.class, 4));
    }
}
