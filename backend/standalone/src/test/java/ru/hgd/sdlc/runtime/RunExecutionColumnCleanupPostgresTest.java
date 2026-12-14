package ru.hgd.sdlc.runtime;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class RunExecutionColumnCleanupPostgresTest {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String BEFORE = "before-run-execution-cleanup.yaml";
    private static final String CLEANUP = "db/changelog/137-run-execution-column-cleanup.sql";
    private static final String LAST_LEGACY_INCLUDE = "      file: db/changelog/136-run-artifact-review-comments.sql\n";
    private static final String AUDIT = "db/maintenance/audit-run-execution-column-cleanup.sql";

    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    private Path tempDir;

    @Test
    void auditIdentifiesLegacyGateConflictAndCheckoutGapsWithoutPrintingData() throws Exception {
        JdbcTemplate jdbc = legacyDatabase();
        UUID awaitingCheckout = insertRun(jdbc, "CREATED", "REQUIRE_ALL_GATES", false, null);
        UUID legacyNoBinding = insertRun(jdbc, "COMPLETED", "SKIP_ALL_GATES", false, null);
        UUID checkedOut = insertRun(jdbc, "COMPLETED", "REQUIRE_PO_GATES_ONLY", true, "base-web");
        UUID conflict = insertRun(jdbc, "COMPLETED", "REQUIRE_ALL_GATES", true, "unknown-base");
        jdbc.update("UPDATE runs SET context_root_dir = '/private/fixture' WHERE id = ?", checkedOut);
        insertBinding(jdbc, awaitingCheckout, "web", 0, null);
        insertBinding(jdbc, checkedOut, "web", 0, null);
        insertBinding(jdbc, checkedOut, "api", 1, "base-api");
        insertBinding(jdbc, conflict, "web", 0, "other-base");
        insertAudit(jdbc, checkedOut, "checkout_started", """
                {"repositories":[{"alias":"web"},{"alias":"api"},{"alias":"missing"}]}
                """, 1);
        insertAudit(jdbc, checkedOut, "checkout_finished", """
                {"repositories":[{"alias":"web","status":"checked_out","head":"base-web"},
                                 {"alias":"api","status":"skipped_existing"}]}
                """, 2);

        var findings = jdbc.queryForList(resource(AUDIT));
        assertFinding(findings, "context_root_set", checkedOut, 1);
        assertFinding(findings, "gate_mode_REQUIRE_ALL_GATES_skip_gates_true", conflict, 1);
        assertFinding(findings, "binding_count_0", legacyNoBinding, 1);
        assertFinding(findings, "binding_count_2", checkedOut, 1);
        assertFinding(findings, "no_legacy_or_binding_sha", awaitingCheckout, 2);
        assertFinding(findings, "alias_sha_empty", awaitingCheckout, 2);
        assertFinding(findings, "checkout_alias_binding_missing", checkedOut, 1);
        assertFinding(findings, "checkout_sha_missing_or_different", checkedOut, 1);
        assertFinding(findings, "legacy_sha_without_first_binding_match", conflict, 2);
        assertThat(findings.toString()).doesNotContain("/private/fixture", "example.invalid", "unknown-base");
    }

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
    void upgradeTransfersOnlyProvenAliasAndPreservesHistory() throws Exception {
        JdbcTemplate jdbc = legacyDatabase();
        UUID run = insertRun(jdbc, "COMPLETED", "REQUIRE_PO_GATES_ONLY", true, "base-web");
        UUID legacy = insertRun(jdbc, "COMPLETED", "SKIP_ALL_GATES", false, null);
        UUID created = insertRun(jdbc, "CREATED", "REQUIRE_ALL_GATES", false, null);
        UUID attempt = UUID.randomUUID();
        UUID artifact = UUID.randomUUID();
        jdbc.update("""
                UPDATE runs SET workspace_root='/test/run', context_root_dir='/test/run/.hgsdlc/context',
                    cleared_at=now(), context_file_manifest_json='[".hgsdlc/user_ctx/spec.md"]', resource_version=7
                WHERE id=?
                """, run);
        insertBinding(jdbc, run, "web", 0, null);
        insertBinding(jdbc, run, "api", 1, "base-api");
        insertBinding(jdbc, created, "web", 0, null);
        insertAudit(jdbc, run, "checkout_started", """
                {"repositories":[{"alias":"web"},{"alias":"api"}]}
                """, 1);
        insertAudit(jdbc, run, "checkout_finished", """
                {"repositories":[{"alias":"web","status":"checked_out","head":"base-web"},
                                 {"alias":"api","status":"checked_out","head":"base-api"}]}
                """, 2);
        jdbc.update("""
                INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, 'start', 'command', 1, 'SUCCEEDED', now())
                """, attempt, run);
        jdbc.update("""
                INSERT INTO artifact_versions(id, run_id, node_execution_id, node_id, artifact_key, path, scope, kind, created_at)
                VALUES (?, ?, ?, 'start', 'output', 'output.txt', 'run', 'file', now())
                """, artifact, run, attempt);
        var columnsBefore = columns(jdbc);
        var indexesBefore = indexes(jdbc);
        var constraintsBefore = constraints(jdbc);
        var checksums = jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY orderexecuted");
        var bindings = jdbc.queryForList("SELECT id FROM run_repositories WHERE run_id=? ORDER BY selection_order", UUID.class, run);

        migrate(dataSource(), CLEANUP);
        migrate(dataSource(), CLEANUP);

        assertNoLegacyColumns(jdbc);
        assertThat(jdbc.queryForList("SELECT id FROM runs", UUID.class)).containsExactlyInAnyOrder(run, legacy, created);
        assertThat(jdbc.queryForMap("""
                SELECT workspace_root, context_file_manifest_json, resource_version, gate_mode FROM runs WHERE id=?
                """, run)).containsEntry("workspace_root", "/test/run")
                .containsEntry("context_file_manifest_json", "[\".hgsdlc/user_ctx/spec.md\"]")
                .containsEntry("resource_version", 7L)
                .containsEntry("gate_mode", "REQUIRE_PO_GATES_ONLY");
        assertThat(jdbc.queryForList("SELECT id FROM run_repositories WHERE run_id=? ORDER BY selection_order",
                UUID.class, run)).containsExactlyElementsOf(bindings);
        assertThat(jdbc.queryForList("SELECT base_head_sha FROM run_repositories WHERE run_id=? ORDER BY selection_order",
                String.class, run)).containsExactly("base-web", "base-api");
        assertThat(jdbc.queryForObject("SELECT base_head_sha FROM run_repositories WHERE run_id=?", String.class, created))
                .isNull();
        assertThat(jdbc.queryForObject("SELECT run_id FROM node_executions WHERE id=?", UUID.class, attempt)).isEqualTo(run);
        assertThat(jdbc.queryForObject("SELECT node_execution_id FROM artifact_versions WHERE id=?", UUID.class, artifact))
                .isEqualTo(attempt);
        assertThat(jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY orderexecuted"))
                .hasSize(checksums.size() + 2).containsAll(checksums);
        assertThat(columns(jdbc)).containsExactlyElementsOf(columnsBefore.stream()
                .filter(name -> !List.of("runs.context_root_dir", "runs.skip_gates", "runs.base_head_sha").contains(name))
                .toList());
        assertThat(indexes(jdbc)).containsExactlyElementsOf(indexesBefore);
        assertThat(constraints(jdbc)).containsExactlyElementsOf(constraintsBefore);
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

    private void assertFinding(List<Map<String, Object>> findings, String category, UUID runId, long count) {
        assertThat(findings).anySatisfy(row -> {
            assertThat(row.get("category")).isEqualTo(category);
            assertThat(row.get("run_count")).isEqualTo(count);
            assertThat(row.get("run_ids").toString()).contains(runId.toString());
        });
    }

    private JdbcTemplate legacyDatabase() throws Exception {
        String master = resource(MASTER);
        int boundary = master.indexOf(LAST_LEGACY_INCLUDE);
        assertThat(boundary).isNotNegative();
        Files.writeString(tempDir.resolve(BEFORE), master.substring(0, boundary + LAST_LEGACY_INCLUDE.length()));
        migrate(dataSource(), BEFORE);
        return new JdbcTemplate(dataSource());
    }

    private DataSource dataSource() {
        return new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private void migrate(DataSource dataSource, String changelog) throws Exception {
        try (var resources = new CompositeResourceAccessor(new DirectoryResourceAccessor(tempDir), new ClassLoaderResourceAccessor());
             var connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(changelog, resources, database).update(new Contexts());
        }
    }

    private String resource(String path) throws Exception {
        try (var input = getClass().getClassLoader().getResourceAsStream(path)) {
            assertThat(input).isNotNull();
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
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

    private void insertAudit(JdbcTemplate jdbc, UUID runId, String type, String payload, int sequence) {
        jdbc.update("""
                INSERT INTO audit_events(id, run_id, sequence_no, event_type, event_time, actor_type, payload_json)
                VALUES (?, ?, ?, ?, now(), 'SYSTEM', ?)
                """, UUID.randomUUID(), runId, sequence, type, payload);
    }
}
