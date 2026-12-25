package ru.hgd.sdlc.scheduler;

import com.zaxxer.hikari.HikariDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

@Testcontainers(disabledWithoutDocker = true)
class SchedulerRecoveryPostgresTest extends SchedulerRecoveryContracts {
    @Container static final PostgreSQLContainer<?> postgres = TestPostgres.database();

    @Override HikariDataSource datasource() {
        var ds = new HikariDataSource();
        ds.setJdbcUrl(postgres.getJdbcUrl());
        ds.setUsername(postgres.getUsername());
        ds.setPassword(postgres.getPassword());
        ds.setMaximumPoolSize(10);
        return ds;
    }
}
