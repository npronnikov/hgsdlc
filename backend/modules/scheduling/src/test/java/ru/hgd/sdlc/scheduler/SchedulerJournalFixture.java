package ru.hgd.sdlc.scheduler;

import com.zaxxer.hikari.HikariDataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import ru.hgd.sdlc.adapters.persistence.scheduling.JdbcSchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerAdmission;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Журнал на настоящей базе для обоих контрактов — журнала и восстановления. Контракты не наследуют друг друга:
 * иначе задачи журнала выполнялись бы в каждом подклассе восстановления, в том числе дважды на PostgreSQL.
 */
abstract class SchedulerJournalFixture {
    HikariDataSource datasource;
    JdbcTemplate jdbc;
    JdbcSchedulerInvocationJournal journal;
    SchedulerWorkerAdmission workerAdmission;
    static final SchedulerTarget GLOBAL = SchedulerTarget.global();
    static final SchedulerJobResult SUCCESS = SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(1, 1, 0, 0));

    abstract HikariDataSource datasource();

    @BeforeEach void setup() throws Exception {
        datasource = datasource();
        jdbc = new JdbcTemplate(datasource);
        jdbc.execute("DROP TABLE IF EXISTS scheduler_delivery_attempts");
        jdbc.execute("DROP TABLE IF EXISTS scheduler_job_executions");
        jdbc.execute("DROP TABLE IF EXISTS scheduled_tasks");
        jdbc.execute("DROP TABLE IF EXISTS databasechangelog");
        jdbc.execute("DROP TABLE IF EXISTS databasechangeloglock");
        jdbc.execute("DROP TABLE IF EXISTS business_effects");
        jdbc.execute("DROP TABLE IF EXISTS run_workers");
        jdbc.execute("CREATE TABLE run_workers (schedule_leader boolean NOT NULL)");
        jdbc.execute("INSERT INTO run_workers VALUES (TRUE)");
        SpringLiquibase liquibase = new SpringLiquibase();
        liquibase.setDataSource(datasource);
        liquibase.setChangeLog("classpath:db/changelog/153-scheduler-journal.sql");
        liquibase.afterPropertiesSet();
        assertThat(jdbc.queryForObject("SELECT schedule_leader FROM run_workers", Boolean.class)).isFalse();
        jdbc.execute("CREATE TABLE business_effects (id uuid primary key)");
        workerAdmission = mock(SchedulerWorkerAdmission.class);
        when(workerAdmission.lockReady(anyString(), any(UUID.class))).thenReturn(true);
        journal = new JdbcSchedulerInvocationJournal(jdbc, new DataSourceTransactionManager(datasource), workerAdmission);
    }

    @AfterEach void cleanup() {
        datasource.close();
    }

    SchedulerTaskData task() {
        return SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, Instant.now());
    }
}
