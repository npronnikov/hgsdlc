package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.hgd.sdlc.bootstrap.WorkerSchemaBootstrapTest.assertCompletedMigration;
import static ru.hgd.sdlc.bootstrap.WorkerSchemaBootstrapTest.assertInterruptedMigrationUnchanged;
import static ru.hgd.sdlc.bootstrap.WorkerSchemaBootstrapTest.assertNormalMasterStartup;
import static ru.hgd.sdlc.bootstrap.WorkerSchemaBootstrapTest.prepareInterruptedMigration;

@Testcontainers(disabledWithoutDocker = true)
class WorkerSchemaApiBootstrapPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void runtimeRefusesUnmigratedDatabaseWhenLiquibaseIsDisabled() {
        var database = database("unmigrated");
        assertThatThrownBy(() -> {
            try (var context = startApi(database, "--spring.liquibase.enabled=false", "--spring.sql.init.mode=never")) {
                // A real API database requires the finalized schema too.
            }
        }).hasStackTraceContaining("Worker execution v2 requires completed cutover and schema migrations");
    }

    @Test
    void normalStartupMigratesAnEmptyDatabaseWithoutRegisteringAWorkerInApiRole() {
        var database = database("fresh");
        try (var context = startApi(database)) {
            assertNormalMasterStartup(context, "140-worker-execution-v2-cutover-postgresql");
            assertThat(context.getBean(JdbcTemplate.class).queryForObject("SELECT count(*) FROM run_workers", Integer.class))
                    .isZero();
        }
    }

    @Test
    void currentRuntimeRequiresCompletionOfAnInterruptedClusterMigration() throws Exception {
        var database = database("interrupted");
        var appliedChanges = prepareInterruptedMigration(database);
        assertThatThrownBy(() -> {
            try (var context = startApi(database, "--spring.liquibase.enabled=false")) {
                // A partially migrated database cannot admit API runtime writes.
            }
        }).hasStackTraceContaining("Worker execution v2 requires completed cutover and schema migrations");
        assertThatThrownBy(() -> {
            try (var context = startApi(database, "--spring.liquibase.drop-first=true")) {
                // Restarting the interrupted migration must preserve its database.
            }
        }).hasStackTraceContaining("spring.liquibase.drop-first is unsupported for worker execution v2 startup");
        assertInterruptedMigrationUnchanged(database, appliedChanges);

        try (var context = startApi(database)) {
            assertCompletedMigration(database, appliedChanges);
            assertThat(context.getBean(JdbcTemplate.class).queryForObject("SELECT count(*) FROM run_workers", Integer.class))
                    .isZero();
        }
    }

    private DriverManagerDataSource database(String suffix) {
        String name = "worker_schema_" + suffix;
        var admin = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        new JdbcTemplate(admin).execute("CREATE DATABASE " + name);
        String url = "jdbc:postgresql://%s:%d/%s".formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(5432), name);
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private ConfigurableApplicationContext startApi(DriverManagerDataSource database, String... overrides) {
        var arguments = new ArrayList<>(List.of("--server.port=0", "--hgsdlc.application.role=api",
                "--spring.datasource.url=" + database.getUrl(), "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword()));
        arguments.addAll(List.of(overrides));
        return new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test").run(arguments.toArray(String[]::new));
    }
}
