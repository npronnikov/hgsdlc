package ru.hgd.sdlc.runtime;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class RunExecutionColumnCleanupPostgresTest {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String BEFORE = "db/changelog/db.changelog-before-cluster.yaml";
    private static final String CLEANUP = "db/changelog/137-run-execution-column-cleanup.sql";

    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void freshInstallHasOnlyAliasShaAndUpgradeIsRepeatable() throws Exception {
        var jdbc = new JdbcTemplate(dataSource());
        migrate(dataSource(), MASTER);
        assertNoLegacyColumns(jdbc);
        migrate(dataSource(), MASTER);
        assertNoLegacyColumns(jdbc);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runs", Integer.class)).isZero();
    }

    @Test
    void upgradeRemovesRetiredColumnsWithoutChangingOtherSchemaObjects() throws Exception {
        JdbcTemplate jdbc = legacyDatabase();
        var columnsBefore = columns(jdbc);
        var indexesBefore = indexes(jdbc);
        var constraintsBefore = constraints(jdbc);
        var checksums = jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY orderexecuted");

        migrate(dataSource(), CLEANUP);
        migrate(dataSource(), CLEANUP);

        assertNoLegacyColumns(jdbc);
        assertThat(jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY orderexecuted"))
                .hasSize(checksums.size() + 2).containsAll(checksums);
        assertThat(columns(jdbc)).containsExactlyElementsOf(columnsBefore.stream()
                .filter(name -> !List.of("runs.context_root_dir", "runs.skip_gates", "runs.base_head_sha").contains(name))
                .toList());
        assertThat(indexes(jdbc)).containsExactlyElementsOf(indexesBefore);
        assertThat(constraints(jdbc)).containsExactlyElementsOf(constraintsBefore);
        migrate(dataSource(), MASTER);
        assertNoLegacyColumns(jdbc);
    }

    @Test
    void upgradeRejectsGateConflictAndUnattributedShaWithoutUpdatingRows() throws Exception {
        JdbcTemplate jdbc = legacyDatabase();
        UUID conflict = insertRun(jdbc, "COMPLETED", "REQUIRE_ALL_GATES", true, "unattributed");
        insertBinding(jdbc, conflict, "web", 0, null);
        insertBinding(jdbc, conflict, "api", 1, "unattributed");

        assertThatThrownBy(() -> migrate(dataSource(), CLEANUP))
                .hasStackTraceContaining("gate_mode_conflict")
                .hasStackTraceContaining(conflict.toString());
        jdbc.update("UPDATE runs SET skip_gates=false WHERE id=?", conflict);
        assertThatThrownBy(() -> migrate(dataSource(), CLEANUP))
                .hasStackTraceContaining("legacy_sha_unattributed")
                .hasStackTraceContaining(conflict.toString());

        assertThat(legacyColumns(jdbc)).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT base_head_sha FROM runs WHERE id=?", String.class, conflict))
                .isEqualTo("unattributed");
        assertThat(jdbc.queryForObject("SELECT base_head_sha FROM run_repositories WHERE run_id=? AND alias='web'",
                String.class, conflict)).isNull();
    }

    private List<String> columns(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT table_name || '.' || column_name FROM information_schema.columns
                WHERE table_schema=current_schema() ORDER BY table_name, column_name
                """, String.class);
    }

    private List<String> indexes(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT indexdef FROM pg_indexes WHERE schemaname=current_schema() ORDER BY tablename, indexname
                """, String.class);
    }

    private List<String> constraints(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint
                WHERE connamespace=current_schema()::regnamespace ORDER BY conname, conrelid
                """, String.class);
    }

    private void assertNoLegacyColumns(JdbcTemplate jdbc) {
        assertThat(legacyColumns(jdbc)).isEmpty();
        assertThat(jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns WHERE table_name='run_repositories'
                """, String.class)).contains("base_head_sha");
    }

    private List<String> legacyColumns(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema=current_schema() AND table_name='runs'
                    AND column_name IN ('context_root_dir', 'base_head_sha', 'skip_gates')
                """, String.class);
    }

    private JdbcTemplate legacyDatabase() throws Exception {
        migrate(dataSource(), BEFORE);
        return new JdbcTemplate(dataSource());
    }

    private DataSource dataSource() {
        return new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private void migrate(DataSource dataSource, String changelog) throws Exception {
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(changelog, resources, database).update(new Contexts());
        }
    }

    private UUID insertRun(JdbcTemplate jdbc, String status, String gateMode, boolean skipGates, String baseSha) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO runs(id, project_id, target_branch, flow_canonical_name, flow_snapshot_json, status,
                    current_node_id, feature_request, created_by, created_at, work_branch, gate_mode, launch_source, skip_gates, base_head_sha)
                VALUES (?, ?, 'main', 'legacy@1', '{}', ?, 'start', 'fixture', 'test', now(), 'work', ?, 'RUN_CONSOLE', ?, ?)
                """, id, UUID.randomUUID(), status, gateMode, skipGates, baseSha);
        return id;
    }

    private void insertBinding(JdbcTemplate jdbc, UUID runId, String alias, int order, String sha) {
        jdbc.update("""
                INSERT INTO run_repositories(id, run_id, alias, repo_url, target_branch, work_branch,
                    selection_order, base_head_sha, created_at, updated_at)
                VALUES (?, ?, ?, 'https://example.invalid/repo.git', 'main', 'work', ?, ?, now(), now())
                """, UUID.randomUUID(), runId, alias, order, sha);
    }

}
