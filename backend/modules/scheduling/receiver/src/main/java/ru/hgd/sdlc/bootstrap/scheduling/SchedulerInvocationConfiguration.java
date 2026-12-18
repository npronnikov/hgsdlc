package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.persistence.scheduling.JdbcSchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerAdmission;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;

import java.time.Duration;
import java.util.List;

@Configuration(proxyBeanMethods = false)
public class SchedulerInvocationConfiguration {
    @Bean
    JdbcSchedulerInvocationJournal schedulerInvocationJournal(JdbcTemplate jdbc, PlatformTransactionManager transactions,
                                                             SchedulerWorkerAdmission admission) {
        return new JdbcSchedulerInvocationJournal(jdbc, transactions, admission);
    }

    @Bean(destroyMethod = "close")
    SchedulerInvocationExecutor schedulerInvocationExecutor(SchedulerInvocationJournal journal,
                                                           List<ScheduledJobHandler> handlers, Environment env) {
        return new SchedulerInvocationExecutor(journal, handlers,
                env.getProperty("hgsdlc.scheduler.execution-lease", Duration.class, Duration.ofMinutes(1)),
                env.getProperty("hgsdlc.scheduler.execution-heartbeat", Duration.class, Duration.ofSeconds(10)),
                env.getProperty("hgsdlc.scheduler.receiver-threads", Integer.class, 4));
    }
}
