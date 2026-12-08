package ru.hgd.sdlc.runtime;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class WorkerRegistryPostgresTest {
    private static final String SCHEMA = "db/changelog/138-worker-execution-v2-schema.sql";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrateRegistry() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        try (var connection = dataSource.getConnection(); var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(SCHEMA, resources, database).update(new Contexts());
        }
    }

    @AfterEach
    void clearRegistry() {
        jdbc.execute("TRUNCATE run_workers");
    }

    @Test
    void registrySchemaContainsOnlyPlannedRegistrationData() {
        assertThat(jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'run_workers'
                """, String.class)).containsExactlyInAnyOrder("worker_id", "incarnation_id", "endpoint_uri",
                "state", "last_heartbeat_at", "capacity", "workspace_root", "execution_profile_key",
                "settings_applied_revision", "schedule_leader", "catalog_owner", "settings_apply_json");
        assertThat(jdbc.queryForList("SELECT tablename FROM pg_tables WHERE schemaname = 'public'", String.class))
                .containsExactlyInAnyOrder("run_workers", "databasechangelog", "databasechangeloglock");
        assertThatThrownBy(() -> insert("wrong-state", "ONLINE", 1)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert("negative-capacity", "STARTING", -1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void scheduledLeadershipAndCatalogOwnershipAreIndependentlyUnique() {
        insert("first", "READY", 1);
        insert("second", "STARTING", 2);
        jdbc.update("UPDATE run_workers SET schedule_leader = true, catalog_owner = true WHERE worker_id = 'first'");
        assertThatThrownBy(() -> jdbc.update("UPDATE run_workers SET schedule_leader = true WHERE worker_id = 'second'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE run_workers SET catalog_owner = true WHERE worker_id = 'second'"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void insert(String name, String state, int capacity) {
        jdbc.update("""
                INSERT INTO run_workers(worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key)
                VALUES (?, ?, 'http://worker:8080', ?, clock_timestamp(), ?, '/tmp/workspace', 'qwen')
                """, name, UUID.randomUUID(), state, capacity);
    }
}
