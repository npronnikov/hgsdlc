package ru.hgd.sdlc.runtime;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.bootstrap.secret.EncryptedDbSecretStore;
import ru.hgd.sdlc.bootstrap.secret.SecretStoreRepository;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.bootstrap.secret.SecretStoreEntry;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class ClusterConfigurationMigrationPostgresTest {
    private static final String BEFORE_CLUSTER = "db/changelog/db.changelog-before-cluster.yaml";
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String CUTOVER_SETTING = "_internal.worker_execution_v2_cutover";
    private static final String SCHEMA_SETTING = "_internal.worker_execution_v2_schema";
    private static final String COMPATIBILITY_SETTING = "_internal.worker_execution_v2_compatibility";
    private static final String CUTOVER_CHANGESET = "140-worker-execution-v2-cutover-postgresql";
    private static final String REVISION_SETTING = "_internal.settings_revision";

    // Contract inventory. Keep independent of what Liquibase actually truncates.
    private static final List<String> CLEARED = List.of(
            "artifact_versions", "assistant_chat_messages", "assistant_conversations", "assistant_proposals",
            "audit_events", "benchmark_basket_cases", "benchmark_case_evidence", "benchmark_comparison_snapshots",
            "benchmark_evaluations", "benchmark_judge_configs", "benchmark_process_metrics", "benchmark_recommendations",
            "benchmark_run_cases", "benchmark_runs", "benchmark_user_decisions", "debug_continuations",
            "external_gate_callback", "external_gate_exchange", "external_gate_execution", "failure_snapshot_operations",
            "gate_conversation_link", "gate_instances", "gate_review_comments", "gate_review_cycles", "gate_review_replies",
            "gate_review_slots", "idempotency_keys", "node_executions", "outbound_hook_record", "run_external_gate_binding",
            "run_outbound_hook", "run_purge_audit", "run_repositories", "run_workspace_cleanup_log", "runs", "server_metric_samples", "sessions");
    private static final List<String> KEPT = List.of(
            "api_key_allowed_projects", "api_keys", "auth_bootstrap_state", "benchmark_baskets", "benchmarks",
            "external_adapter_config", "external_gate_secrets", "flows", "mcp_server_secrets", "mcp_server_settings",
            "outbound_hook", "project_launch_profile", "project_publication_templates", "project_repositories", "projects",
            "publication_approvals", "publication_jobs", "publication_requests", "run_schedules", "scm_providers",
            "skill_files", "skills", "subagents", "system_settings", "tags", "teams", "user_identity_links", "user_roles", "users");
    private static final List<String> ADDED = List.of(
            "run_workers", "run_input_files", "workspace_cleanup_jobs", "agent_model_catalog", "catalog_operation_lease",
            "run_read_revisions", "scheduled_tasks", "scheduler_job_executions", "scheduler_delivery_attempts", "notification_deliveries");
    // Журнал действий появляется при обновлении из своего changelog (схема audit и своя таблица истории
    // в основной схеме), не очищается переходом и в истории платформы не значится
    private static final List<String> AUDIT_TABLES = List.of(
            "user_activity_event_refs", "user_activity_events", "user_activity_job_lease", "user_activity_quarantine");
    /** История changelog журнала лежит в основной схеме — рядом с историей платформы, не в ней. */
    private static final List<String> AUDIT_HISTORY = List.of("audit_databasechangelog", "audit_databasechangelog_lock");
    private static final List<String> CHANGELOG = List.of("databasechangelog", "databasechangeloglock");
    private static final String MARKER_FAILURE = "worker-v2 fixture failure before cutover marker";
    private static final byte[] TEST_KEY = new byte[32];
    private static final byte[] TEST_SECRET = "disposable-cutover-secret".getBytes(StandardCharsets.UTF_8);

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    Path previousVolume;

    @Test
    void normalBootClearsMasterHistoryAndPreservesNewRunsOnRestart() throws Exception {
        var ds = database("runtime_upgrade");
        migrate(ds, BEFORE_CLUSTER, new Contexts());
        var jdbc = new JdbcTemplate(ds);
        String secretRef = seed(ds, jdbc);
        jdbc.update("UPDATE runs SET status='COMPLETED' WHERE status='SUCCEEDED'");
        jdbc.update("UPDATE runs SET skip_gates = TRUE WHERE status='QUEUED' AND gate_mode='REQUIRE_ALL_GATES'");
        var oldHistory = snapshot(jdbc, CHANGELOG).get("databasechangelog");
        var definitions = keptDefinitions(jdbc);
        var preserved = new LinkedHashMap<String, List<String>>();
        for (String table : List.of("projects", "project_repositories", "run_schedules", "scm_providers",
                "mcp_server_settings", "mcp_server_secrets", "external_adapter_config", "external_gate_secrets")) {
            preserved.put(table, definitions.get(table));
        }

        bootApi(ds);

        assertClusterSchema(jdbc, "0");
        assertEmpty(jdbc, CLEARED.stream()
                .map(table -> "server_metric_samples".equals(table) ? "worker_metric_samples" : table).toList());
        assertThat(keptDefinitions(jdbc)).containsAllEntriesOf(preserved);
        assertThat(setting(jdbc, "fixture.setting")).containsExactly("retained");
        assertThat(secretStore(jdbc, "secret_store_entries").resolve(secretRef)).isEqualTo(TEST_SECRET);
        assertRuntimeReferencesReset(jdbc);
        assertThat(jdbc.queryForList("""
                SELECT id FROM databasechangelog
                WHERE id LIKE '136-%' OR id LIKE '140-%' OR id LIKE '137-%' OR id LIKE '143-%'
                ORDER BY orderexecuted
                """, String.class)).containsExactly("136-ai-clarification", "136-run-artifact-review-comments",
                CUTOVER_CHANGESET, "137-verify-and-transfer-run-base", "137-drop-run-execution-columns");
        assertThat(snapshot(jdbc, CHANGELOG).get("databasechangelog")).containsAll(oldHistory);

        insertWorker(jdbc, "active-owner", true);
        UUID runId = UUID.randomUUID();
        insertRun(jdbc, runId, "active-owner");
        jdbc.update("""
                INSERT INTO audit_events (id, run_id, event_type, event_time, actor_type)
                VALUES (?, ?, 'run_created', now(), 'SYSTEM')
                """, UUID.randomUUID(), runId);
        var migrated = snapshot(jdbc, List.of("runs", "audit_events", "run_workers", "run_schedules", "worker_metric_samples"));
        var migratedHistory = snapshot(jdbc, CHANGELOG).get("databasechangelog");
        bootApi(ds, "active-owner");
        assertThat(snapshot(jdbc, List.copyOf(migrated.keySet()))).isEqualTo(migrated);
        assertThat(snapshot(jdbc, CHANGELOG).get("databasechangelog")).isEqualTo(migratedHistory);
    }

    @Test
    void runRetentionMigrationPreservesLegacyHistoryAndJobs() throws Exception {
        var ds = database("run_retention");
        migrateBefore(ds, "158-run-retention-purge.sql");
        var jdbc = new JdbcTemplate(ds);
        insertWorker(jdbc, "retention-owner", true);
        UUID runId = UUID.randomUUID();
        UUID missingRunId = UUID.randomUUID();
        insertRun(jdbc, runId, "retention-owner");
        jdbc.update("UPDATE runs SET cleared_at=now() WHERE id=?", runId);
        for (UUID id : List.of(runId, missingRunId)) {
            jdbc.update("""
                    INSERT INTO run_workspace_cleanup_log(id,cleaned_at,run_id,run_status,size_bytes,reason,triggered_by)
                    VALUES (?, now(), ?, 'COMPLETED', 10, 'AGE', 'system')
                    """, UUID.randomUUID(), id);
        }
        jdbc.update("""
                INSERT INTO workspace_cleanup_jobs(worker_id,target_kind,target_key,path,last_error)
                VALUES ('retention-owner','RUN',?, '/fixture/old', 'offline')
                """, missingRunId.toString());
        jdbc.update("""
                INSERT INTO run_purge_audit(id,actor,included_benchmark_runs,run_uuids_json,purged_at)
                VALUES (?, 'admin', false, '[]', now())
                """, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO system_settings(setting_key,setting_value,updated_at,updated_by)
                VALUES ('runtime.workspace_retention_days_terminal','13',now(),'admin'),
                       ('runtime.workspace_cleanup_cron','0 0 7 * * *',now(),'admin')
                """);

        migrateRuntime(ds);

        assertThat(setting(jdbc, "runtime.workspace_retention_days_terminal")).containsExactly("13");
        assertThat(setting(jdbc, "runtime.workspace_cleanup_cron")).containsExactly("0 0 7 * * *");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runs WHERE id=? AND cleared_at IS NOT NULL",
                Integer.class, runId)).isOne();
        assertThat(jdbc.queryForObject("SELECT worker_id FROM run_workspace_cleanup_log WHERE run_id=?",
                String.class, runId)).isEqualTo("retention-owner");
        assertThat(jdbc.queryForObject("SELECT worker_id FROM run_workspace_cleanup_log WHERE run_id=?",
                String.class, missingRunId)).isNull();
        assertThat(jdbc.queryForObject("SELECT scheduler_invocation_id FROM run_purge_audit", UUID.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_cleanup_jobs WHERE enqueued_at IS NULL AND last_error='offline'",
                Integer.class)).isOne();
        jdbc.update("""
                INSERT INTO workspace_cleanup_jobs(worker_id,target_kind,target_key,path)
                VALUES ('retention-owner','RUN',?, '/fixture/new')
                """, runId.toString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_cleanup_jobs WHERE enqueued_at IS NOT NULL",
                Integer.class)).isOne();
        assertIndex(jdbc, "idx_run_purge_audit_invocation", "INDEX", "(scheduler_invocation_id)");
    }

    @Test
    void actorReceiptMigrationPreservesHistoricalRowsAndOldReaderContract() throws Exception {
        var ds = database("receipt_actor");
        migrateBefore(ds, "155-idempotency-actor-user-id.sql");
        var jdbc = new JdbcTemplate(ds);
        jdbc.update("""
                INSERT INTO idempotency_keys(id,idempotency_key,scope,request_hash,response_json,created_at,
                    completed_at,response_status)
                VALUES (?, 'completed', 'flows.save', 'legacy-hash', '{"accepted":true}'::jsonb,
                    CURRENT_TIMESTAMP - interval '1 minute', CURRENT_TIMESTAMP, NULL),
                       (?, 'pending', 'skills.save', 'pending-hash', NULL, CURRENT_TIMESTAMP, NULL, NULL),
                       (?, 'system', 'runtime-key', 'system-hash', '{"accepted":true}'::jsonb,
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 202)
                """, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        String oldProjection = """
                SELECT id,idempotency_key,scope,request_hash,response_json::text,created_at,completed_at,response_status
                FROM idempotency_keys ORDER BY idempotency_key
                """;
        var oldRows = jdbc.queryForList(oldProjection);

        migrateRuntime(ds);

        assertThat(jdbc.queryForList(oldProjection)).isEqualTo(oldRows);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE actor_user_id IS NOT NULL",
                Integer.class)).isZero();
        UUID actorId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO idempotency_keys(id,idempotency_key,scope,request_hash,response_json,created_at,
                    completed_at,response_status,actor_user_id)
                VALUES (?, 'new', 'flows.save', 'same-compatible-hash', '{"accepted":true}'::jsonb,
                    CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,200,?)
                """, UUID.randomUUID(), actorId);
        assertThat(jdbc.queryForObject("SELECT request_hash FROM idempotency_keys WHERE idempotency_key='new'",
                String.class)).isEqualTo("same-compatible-hash");
        assertThat(jdbc.queryForObject("SELECT actor_user_id FROM idempotency_keys WHERE idempotency_key='new'",
                UUID.class)).isEqualTo(actorId);
        assertIndex(jdbc, "idx_idempotency_completed_at", "INDEX", "(completed_at, id)");
        assertThat(foreignKeys(jdbc)).noneMatch(fk -> fk.startsWith("idempotency_keys:"));
    }

    @Test
    void readStateMigrationPreservesRevisionRowsAndAllowsOldWritersAndWorkerGrants() throws Exception {
        var ds = database("run_read_state");
        migrateBefore(ds, "157-run-read-state.sql");
        var jdbc = new JdbcTemplate(ds);
        UUID run = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        jdbc.update("INSERT INTO run_read_revisions(run_id,project_id,revision) VALUES (?,?,?)", run, project, 37);
        String oldProjection = "SELECT run_id,project_id,revision FROM run_read_revisions ORDER BY run_id";
        var oldRows = jdbc.queryForList(oldProjection);

        migrateRuntime(ds);

        assertThat(jdbc.queryForList(oldProjection)).isEqualTo(oldRows);
        assertThat(jdbc.queryForObject("SELECT read_state_json FROM run_read_revisions WHERE run_id=?", String.class, run))
                .isEqualTo("{}");
        UUID legacyRun = UUID.randomUUID();
        jdbc.update("INSERT INTO run_read_revisions(run_id,project_id,revision) VALUES (?,?,?)", legacyRun, project, 1);
        jdbc.update("UPDATE run_read_revisions SET revision=revision+1 WHERE run_id=?", legacyRun);
        assertThat(jdbc.queryForObject("SELECT read_state_json FROM run_read_revisions WHERE run_id=?", String.class, legacyRun))
                .isEqualTo("{}");

        String workerPassword = UUID.randomUUID() + "abcdefgh";
        String grants = Files.readString(Path.of("..", "deploy", "k8s", "worker-postgres.sql"))
                .replace(":'worker_password'", "'" + workerPassword + "'");
        try (var connection = ds.getConnection(); var statement = connection.createStatement()) {
            statement.execute(grants);
        }
        var workerDataSource = new DriverManagerDataSource(ds.getUrl(), "hgsdlc_worker", workerPassword);
        var workerJdbc = new JdbcTemplate(workerDataSource);
        UUID workerRun = UUID.randomUUID();
        workerJdbc.update("INSERT INTO run_read_revisions(run_id,project_id,revision) VALUES (?,?,0) ON CONFLICT (run_id) DO NOTHING",
                workerRun, project);
        assertThat(workerJdbc.queryForObject("SELECT read_state_json FROM run_read_revisions WHERE run_id=? FOR UPDATE",
                String.class, workerRun)).isEqualTo("{}");
        workerJdbc.update("UPDATE run_read_revisions SET read_state_json='{}', revision=38, project_id=? WHERE run_id=?",
                project, run);
        assertThat(workerJdbc.queryForObject("SELECT revision FROM run_read_revisions WHERE run_id=?", Long.class, run))
                .isEqualTo(38);
        assertThatThrownBy(() -> workerJdbc.update("UPDATE run_read_revisions SET run_id=? WHERE run_id=?", UUID.randomUUID(), run))
                .hasRootCauseMessage("ERROR: permission denied for table run_read_revisions");
        assertThatThrownBy(() -> workerJdbc.update("DELETE FROM run_read_revisions WHERE run_id=?", run))
                .hasRootCauseMessage("ERROR: permission denied for table run_read_revisions");

        // Журнал действий: рабочий узел дописывает события вместе со ссылками на сущности (поиск по идентификатору);
        // удалять и править ссылки роль не может
        var journalJdbc = new JdbcTemplate(workerDataSource);
        var journalTransactions = new DataSourceTransactionManager(workerDataSource);
        UserActivityEvent journaled = new UserActivityEvent(null, UUID.randomUUID(), Instant.now(), "system", "system",
                "USER_MUTATION", "run.stage_changed", "run", "run-1", null, null, "SUCCESS", null, null, null, null, null,
                null, null, null, false, 1, Map.of("node_id", "build", "run_id", "run-1"), null, null, null, null);
        new JdbcUserActivityStore(journalJdbc, journalTransactions).append(List.of(journaled));
        assertThat(workerJdbc.queryForList("SELECT r.entity_type || ':' || r.entity_id FROM audit.user_activity_event_refs r"
                + " JOIN audit.user_activity_events e ON e.seq = r.seq WHERE e.id = ?", String.class, journaled.id()))
                .containsExactlyInAnyOrder("run:run-1", "node:build");
        assertThatThrownBy(() -> workerJdbc.update("DELETE FROM audit.user_activity_event_refs"))
                .hasRootCauseMessage("ERROR: permission denied for table user_activity_event_refs");
        assertThatThrownBy(() -> workerJdbc.update("UPDATE audit.user_activity_event_refs SET entity_id = 'x'"))
                .hasRootCauseMessage("ERROR: permission denied for table user_activity_event_refs");
    }

    @Test
    void adapterSecretMigrationCompletesPendingDeletionsAndPreservesCurrentBindings() throws Exception {
        var ds = database("pending_adapter_deletion");
        migrateBefore(ds, "147-finalize-external-adapter-secret-deletion.sql");
        var jdbc = new JdbcTemplate(ds);
        var secrets = secretStore(jdbc, "external_gate_secrets");
        String retiredSecret = secrets.store(TEST_SECRET);
        String orphanSecret = secrets.store(TEST_SECRET);
        String activeSecret = secrets.store(TEST_SECRET);
        String retiredId = "fixture@retired";
        seedCurrentGateBinding(jdbc, retiredId, retiredSecret);
        jdbc.update("""
                UPDATE external_adapter_config SET deleted_at = CURRENT_TIMESTAMP,
                    active_display_name = NULL, status = 'DISABLED' WHERE id = ?
                """, retiredId);
        jdbc.update("""
                INSERT INTO external_adapter_config
                    (id, project_id, provider_type, display_name, config_yaml, config_sha256,
                     secret_ref, status, created_at, updated_at, resource_version, deleted_at)
                SELECT 'fixture@orphan', project_id, provider_type, 'Orphan', config_yaml, config_sha256,
                    ?, 'DISABLED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP
                FROM external_adapter_config WHERE id = ?
                """, orphanSecret, retiredId);
        jdbc.update("""
                INSERT INTO external_adapter_config
                    (id, project_id, provider_type, display_name, active_display_name, config_yaml,
                     config_sha256, secret_ref, status, created_at, updated_at, resource_version)
                SELECT 'fixture@active', project_id, provider_type, 'Active', 'Active', config_yaml,
                    config_sha256, ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
                FROM external_adapter_config WHERE id = ?
                """, activeSecret, retiredId);

        migrateRuntime(ds);

        assertThat(jdbc.queryForList("""
                SELECT id FROM external_adapter_config WHERE secret_deleted_at IS NOT NULL
                """, String.class)).containsExactly(retiredId);
        assertThat(jdbc.queryForList("SELECT id FROM external_adapter_config", String.class))
                .containsExactlyInAnyOrder(retiredId, "fixture@active");
        assertThat(jdbc.queryForList("SELECT adapter_id FROM run_external_gate_binding", String.class))
                .containsExactly(retiredId);
        var migratedSecrets = secretStore(jdbc, "secret_store_entries");
        assertThatThrownBy(() -> migratedSecrets.resolve(retiredSecret)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> migratedSecrets.resolve(orphanSecret)).isInstanceOf(IllegalStateException.class);
        assertThat(migratedSecrets.resolve(activeSecret)).isEqualTo(TEST_SECRET);
    }

    @Test
    void pollingMigrationRemovesStoredIntervalsAndReschedulesCurrentPolling() throws Exception {
        var ds = database("global_gate_polling");
        migrateBefore(ds, "148-global-external-gate-polling.sql");
        var jdbc = new JdbcTemplate(ds);
        String adapterId = "fixture@polling";
        var binding = seedCurrentGateBinding(jdbc, adapterId, secretStore(jdbc, "external_gate_secrets").store(TEST_SECRET));
        UUID executionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO external_gate_execution(id,run_id,node_execution_id,node_id,binding_id,adapter_id,
                    provider_type,completion_mode,status,deadline_at,started_at,updated_at,
                    poll_interval_seconds,poll_count,next_poll_at)
                VALUES (?, ?, ?, 'build', ?, ?, 'fixture', 'POLLING', 'WAITING',
                    now() + interval '1 hour', now(), now(), 600, 1, now() + interval '10 minutes')
                """, executionId, binding.runId(), binding.nodeExecutionId(), binding.bindingId(), adapterId);
        jdbc.update("""
                INSERT INTO external_gate_exchange(id,execution_id,sequence_no,direction,exchange_type,
                    request_method,request_url,created_at)
                VALUES (?, ?, 1, 'OUTBOUND', 'POLL', 'GET', 'https://gate.invalid/status', now())
                """, UUID.randomUUID(), executionId);
        var history = snapshot(jdbc, List.of("external_gate_exchange"));

        migrateRuntime(ds);

        assertThat(jdbc.queryForList("""
                SELECT table_name FROM information_schema.columns
                WHERE table_schema = 'public' AND column_name = 'poll_interval_seconds'
                """, String.class)).isEmpty();
        assertThat(jdbc.queryForObject("""
                SELECT next_poll_at <= CURRENT_TIMESTAMP AND poll_count = 1 FROM external_gate_execution
                """, Boolean.class)).isTrue();
        assertThat(snapshot(jdbc, List.of("external_gate_exchange"))).isEqualTo(history);
    }

    @Test
    void catalogOwnerRemovalKeepsOrdinaryCleanupAndPendingPublication() throws Exception {
        var ds = database("catalog_owner_retirement");
        migrateBefore(ds, "151-remove-worker-catalog-owner.sql");
        var jdbc = new JdbcTemplate(ds);
        insertWorker(jdbc, "catalog-owner", true);
        jdbc.update("UPDATE run_workers SET catalog_owner=true WHERE worker_id='catalog-owner'");
        jdbc.update("""
                INSERT INTO workspace_cleanup_jobs(worker_id,target_kind,target_key,path) VALUES
                ('catalog-owner','CATALOG_MIRROR','a123','/fixture/.catalog-repo/a123'),
                ('catalog-owner','RUN','run-key','/fixture/runs/run-key')
                """);
        UUID request = UUID.randomUUID();
        UUID job = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO publication_requests(id,entity_type,entity_id,version,canonical_name,author,status,created_at,updated_at)
                VALUES (?,'SKILL','fixture','1.0','fixture@1.0','operator','PUBLISHING',now(),now())
                """, request);
        jdbc.update("""
                INSERT INTO publication_jobs(id,request_id,entity_type,entity_id,version,status,step,branch_name,pr_url,created_at)
                VALUES (?,?,'SKILL','fixture','1.0','COMPLETED','completed','fixture-branch','https://example.test/pr/1',now())
                """, job, request);

        migrateRuntime(ds);

        assertThat(jdbc.queryForList("SELECT target_kind FROM workspace_cleanup_jobs", String.class)).containsExactly("RUN");
        assertThat(jdbc.queryForObject("SELECT pr_url FROM publication_jobs WHERE id=?", String.class, job))
                .isEqualTo("https://example.test/pr/1");
        assertThat(jdbc.queryForObject("SELECT schedule_leader FROM run_workers WHERE worker_id='catalog-owner'", Boolean.class)).isFalse();
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name='run_workers'", String.class))
                .doesNotContain("catalog_owner");
        assertThat(jdbc.queryForList("SELECT catalog_key FROM catalog_operation_lease", String.class)).containsExactly("catalog");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO workspace_cleanup_jobs(worker_id,target_kind,target_key,path)
                VALUES ('catalog-owner','CATALOG_MIRROR','b123','/fixture/.catalog-repo/b123')
                """)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void normalBootAcceptsOriginalSchemaReceiptsAndRetainsCurrentRuns() throws Exception {
        var ds = database("runtime_previous_schema");
        migrateRuntime(ds);
        var jdbc = new JdbcTemplate(ds);
        jdbc.update("UPDATE databasechangelog SET md5sum=? WHERE id='138-add-run-worker'",
                "9:787f1f5a3f366b4d7df08e233faa332c");
        jdbc.update("UPDATE databasechangelog SET md5sum=? WHERE id='138-add-benchmark-case-owner'",
                "9:9c9f047c97d6be3b82960899dad029be");
        jdbc.update("UPDATE databasechangelog SET md5sum=? WHERE id='138-rename-worker-metrics'",
                "9:b850044f55d04e7fadde1c354e65aa25");
        insertWorker(jdbc, "worker-one", true);
        var runId = UUID.randomUUID();
        insertRun(jdbc, runId, "worker-one");
        String oldCatalogKey = "v1:" + "0".repeat(64);
        jdbc.update("DELETE FROM databasechangelog WHERE id LIKE '145-%'");
        jdbc.execute("ALTER TABLE agent_model_catalog DROP COLUMN configuration_revision");
        jdbc.update("""
                INSERT INTO agent_model_catalog(profile_key, catalog_revision, snapshot_json, refresh_json)
                VALUES (?, 1, '{}', '{"state":"PENDING"}')
                """, oldCatalogKey);
        jdbc.update("""
                INSERT INTO system_settings(setting_key, setting_value, updated_at, updated_by)
                VALUES ('runtime.coding_agent', 'qwen', CURRENT_TIMESTAMP, 'test')
                ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value
                """);
        var before = snapshot(jdbc, List.of("runs", "run_workers"));

        bootApi(ds, "worker-one");

        assertThat(snapshot(jdbc, List.copyOf(before.keySet()))).isEqualTo(before);
        assertThat(setting(jdbc, "runtime.coding_agent")).containsExactly("qwen");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM agent_model_catalog", Integer.class)).isZero();
        jdbc.update("INSERT INTO agent_model_catalog(profile_key) VALUES ('agent:qwen')");
        assertThat(jdbc.queryForObject("SELECT configuration_revision FROM agent_model_catalog", Long.class)).isZero();
    }

    private void bootApi(DriverManagerDataSource ds, String... liveWorkers) {
        try (var context = StandaloneTestEnvironment.application(ApiApplication.class)
                .run("--server.port=0", "--hgsdlc.application.role=api", "--hgsdlc.scheduler.enabled=false",
                        "--spring.datasource.url=" + ds.getUrl(), "--spring.datasource.username=" + ds.getUsername(),
                        "--spring.datasource.password=" + ds.getPassword())) {
            var metrics = context.getBean(ServerMetricStore.class);
            assertThat(metrics.findWorkers()).extracting(Worker::workerId)
                    .containsExactly(liveWorkers);
        }
    }

    @Test
    void populatedUpgradeRollsBackOnMarkerFailureThenPreservesDefinitionsSecretsAndFiles() throws Exception {
        var ds = database("populated");
        migrate(ds, BEFORE_CLUSTER, new Contexts());
        var jdbc = new JdbcTemplate(ds);
        jdbc.update("""
                INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
                VALUES (?, '41', CURRENT_TIMESTAMP, 'fixture')
                """, REVISION_SETTING);
        String secretRef = seed(ds, jdbc);
        List<String> oldTables = oldTableInventory();
        var before = snapshot(jdbc, oldTables);
        var beforeForeignKeys = foreignKeys(jdbc);
        var expectedPreserved = keptDefinitions(jdbc);
        var oldHistory = snapshot(jdbc, CHANGELOG);
        var oldFileHashes = seedPreviousFiles();
        assertThat(setting(jdbc, CUTOVER_SETTING)).isEmpty();
        assertThat(setting(jdbc, REVISION_SETTING)).containsExactly("41");

        installMarkerFault(jdbc);
        assertThatThrownBy(() -> migrateRuntime(ds))
                .isInstanceOf(LiquibaseException.class)
                .hasMessageContaining(MARKER_FAILURE);

        assertThat(snapshot(jdbc, oldTables)).isEqualTo(before);
        assertThat(snapshot(jdbc, CHANGELOG)).isEqualTo(oldHistory);
        assertThat(foreignKeys(jdbc)).isEqualTo(beforeForeignKeys);
        assertThat(fileHashes()).isEqualTo(oldFileHashes);
        assertThat(setting(jdbc, CUTOVER_SETTING)).isEmpty();

        jdbc.execute("DROP TRIGGER fail_before_cutover_marker ON system_settings");
        jdbc.execute("DROP FUNCTION fail_before_cutover_marker()");
        migrateRuntime(ds);

        assertClusterSchema(jdbc, "41");
        assertEmpty(jdbc, CLEARED.stream()
                .map(table -> "server_metric_samples".equals(table) ? "worker_metric_samples" : table).toList());
        assertThat(keptDefinitions(jdbc)).isEqualTo(expectedPreserved);
        assertRuntimeReferencesReset(jdbc);
        assertThat(snapshot(jdbc, CHANGELOG).get("databasechangelog")).containsAll(oldHistory.get("databasechangelog"));
        assertUnlocked(jdbc);
        assertThat(secretStore(jdbc, "secret_store_entries").resolve(secretRef)).isEqualTo(TEST_SECRET);
        assertThat(fileHashes()).isEqualTo(oldFileHashes);
        assertEmpty(jdbc, List.of("workspace_cleanup_jobs"));
    }

    @Test
    void normalBootPreparesFreshDatabaseAndProtectsRunsCreatedAfterCutover() throws Exception {
        var ds = database("fresh");
        bootApi(ds);
        var jdbc = new JdbcTemplate(ds);
        assertEmpty(jdbc, List.of("runs", "audit_events", "run_workers"));
        assertThat(jdbc.queryForList("SELECT id FROM databasechangelog WHERE id LIKE '140-%'", String.class))
                .containsExactly(CUTOVER_CHANGESET);
        assertClusterSchema(jdbc, "0");

        UUID runId = UUID.randomUUID();
        assertThatThrownBy(() -> insertRun(jdbc, runId, null))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("worker_id");
        assertThatThrownBy(() -> insertRun(jdbc, runId, "missing-worker"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("foreign key");
        insertWorker(jdbc, "worker-one", true);
        insertRun(jdbc, runId, "worker-one");
        assertThatThrownBy(() -> insertWorker(jdbc, "duplicate-leader", true))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uq_worker_schedule_leader");
        insertWorker(jdbc, "worker-two", false);
        insertWorker(jdbc, "worker-three", false);
        verifyRunRelationships(jdbc, runId);

        var freshRun = snapshot(jdbc, List.of("runs", "run_workers"));
        var completedChangelog = snapshot(jdbc, CHANGELOG);
        migrateRuntime(ds);
        assertThat(snapshot(jdbc, CHANGELOG)).isEqualTo(completedChangelog);
        assertThat(snapshot(jdbc, List.of("runs", "run_workers"))).isEqualTo(freshRun);

        // A missing Liquibase receipt must not defeat the committed data marker.
        assertThat(jdbc.update("DELETE FROM databasechangelog WHERE author='hgd' AND id=?", CUTOVER_CHANGESET)).isOne();
        migrateRuntime(ds);
        assertThat(snapshot(jdbc, List.of("runs", "run_workers"))).isEqualTo(freshRun);
        assertThat(setting(jdbc, CUTOVER_SETTING)).containsExactly("1");
        assertUnlocked(jdbc);
    }

    @Test
    void cutoverRejectsAnUnexpectedForeignKeyFromPreservedData() throws Exception {
        var ds = database("unexpected_fk");
        migrate(ds, BEFORE_CLUSTER, new Contexts());
        var jdbc = new JdbcTemplate(ds);
        seed(ds, jdbc);
        jdbc.execute("ALTER TABLE projects ADD CONSTRAINT fixture_projects_last_run_fk "
                + "FOREIGN KEY (last_run_id) REFERENCES runs(id)");
        var before = snapshot(jdbc, oldTableInventory());
        var constraints = foreignKeys(jdbc);

        assertThatThrownBy(() -> migrateRuntime(ds))
                .isInstanceOf(LiquibaseException.class)
                .hasMessageContaining("cannot truncate a table referenced in a foreign key constraint");

        assertThat(snapshot(jdbc, oldTableInventory())).isEqualTo(before);
        assertThat(foreignKeys(jdbc)).isEqualTo(constraints);
        assertThat(setting(jdbc, CUTOVER_SETTING)).isEmpty();
        assertUnlocked(jdbc);
    }

    @Test
    void runtimeFailsOnExistingCleanupTableWithMissingReceipt() throws Exception {
        var ds = database("lost_schema_receipt");
        migrate(ds, BEFORE_CLUSTER, new Contexts());
        var jdbc = new JdbcTemplate(ds);
        String cleanupReceipt = "SELECT id FROM databasechangelog WHERE id='138-create-workspace-cleanup-jobs'";
        jdbc.execute("""
                CREATE FUNCTION fail_schema_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.id = '138-create-workspace-cleanup-jobs' THEN
                        RAISE EXCEPTION 'fixture refused cleanup table receipt';
                    END IF;
                    RETURN NEW;
                END; $$;
                CREATE TRIGGER reject_schema_receipt BEFORE INSERT ON databasechangelog
                FOR EACH ROW EXECUTE FUNCTION fail_schema_receipt();
                """);

        assertThatThrownBy(() -> bootApi(ds)).hasStackTraceContaining("fixture refused cleanup table receipt");

        assertThat(tableNames(jdbc)).contains("workspace_cleanup_jobs");
        assertThat(jdbc.queryForList(cleanupReceipt, String.class)).isEmpty();
        assertThat(setting(jdbc, SCHEMA_SETTING)).isEmpty();
        assertUnlocked(jdbc);
        jdbc.execute("DROP TRIGGER reject_schema_receipt ON databasechangelog");

        assertThatThrownBy(() -> bootApi(ds))
                .hasStackTraceContaining("138-create-workspace-cleanup-jobs")
                .hasStackTraceContaining("relation \"workspace_cleanup_jobs\" already exists");
        assertThat(jdbc.queryForList(cleanupReceipt, String.class)).isEmpty();
        assertThat(setting(jdbc, SCHEMA_SETTING)).isEmpty();
        assertThat(setting(jdbc, COMPATIBILITY_SETTING)).isEmpty();
        assertUnlocked(jdbc);
    }

    @Test
    void runtimeRetriesRecoveryColumnsAfterLiquibaseReceiptFails() throws Exception {
        var ds = database("lost_recovery_receipt");
        migrate(ds, BEFORE_CLUSTER, new Contexts());
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("""
                CREATE FUNCTION reject_recovery_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.id = '146-worker-operator-recovery' THEN
                        RAISE EXCEPTION 'fixture refused worker recovery receipt';
                    END IF;
                    RETURN NEW;
                END; $$;
                CREATE TRIGGER reject_recovery_receipt BEFORE INSERT ON databasechangelog
                FOR EACH ROW EXECUTE FUNCTION reject_recovery_receipt();
                """);

        String recoveryColumns = """
                SELECT column_name FROM information_schema.columns
                WHERE table_schema='public' AND table_name='run_workers'
                  AND column_name IN ('recovery_problem_json', 'recovery_confirmations_json')
                """;
        String recoveryReceipt = "SELECT exectype FROM databasechangelog WHERE id='146-worker-operator-recovery'";
        assertThatThrownBy(() -> bootApi(ds)).hasStackTraceContaining("fixture refused worker recovery receipt");
        assertThat(jdbc.queryForList(recoveryColumns, String.class))
                .containsExactlyInAnyOrder("recovery_problem_json", "recovery_confirmations_json");
        assertThat(jdbc.queryForList(recoveryReceipt, String.class)).isEmpty();
        var cutoverReceipt = jdbc.queryForList("""
                SELECT dateexecuted FROM databasechangelog WHERE id=?
                """, Timestamp.class, CUTOVER_CHANGESET);
        assertThat(cutoverReceipt).hasSize(1);
        assertUnlocked(jdbc);
        jdbc.execute("DROP TRIGGER reject_recovery_receipt ON databasechangelog");

        bootApi(ds);

        assertThat(jdbc.queryForList(recoveryColumns, String.class))
                .containsExactlyInAnyOrder("recovery_problem_json", "recovery_confirmations_json");
        assertThat(jdbc.queryForList(recoveryReceipt, String.class)).containsExactly("EXECUTED");
        assertThat(jdbc.queryForList("""
                SELECT dateexecuted FROM databasechangelog WHERE id=?
                """, Timestamp.class, CUTOVER_CHANGESET)).isEqualTo(cutoverReceipt);
        assertClusterSchema(jdbc, "0");
        assertUnlocked(jdbc);
    }

    @Test
    void schemaRestoresOnlyMissingChecksumsForLegacyPublishedFlows() throws Exception {
        var ds = database("legacy_flow_checksum");
        migrate(ds, BEFORE_CLUSTER, new Contexts());
        var jdbc = new JdbcTemplate(ds);
        seed(ds, jdbc);
        String yaml = "id: legacy-fixture\ntitle: Архивный Flow ✅";
        jdbc.update("""
                INSERT INTO flows(id,flow_id,version,canonical_name,status,title,start_node_id,flow_yaml,
                    saved_by,saved_at,coding_agent,publication_status,scope)
                VALUES (?,'legacy-fixture','1.0','legacy-fixture@1.0','PUBLISHED','Legacy Flow','build',?,
                    'migration-test',now(),'codex','PUBLISHED','team')
                """, UUID.randomUUID(), yaml);

        migrateRuntime(ds);

        String checksum = jdbc.queryForObject("SELECT checksum FROM flows WHERE canonical_name='legacy-fixture@1.0'",
                String.class);
        assertThat(checksum).isEqualTo("sha256:" + ChecksumUtil.sha256(yaml));
        var oldFlow = new FlowVersion();
        oldFlow.setCanonicalName("legacy-fixture@1.0");
        oldFlow.setStatus(FlowStatus.PUBLISHED);
        oldFlow.setFlowYaml(yaml);
        oldFlow.setChecksum(checksum);
        assertThat(new CatalogContentResolver(null, null).resolveRuntimeFlowYaml(oldFlow)).isEqualTo(yaml);
        assertThat(jdbc.queryForObject("SELECT checksum FROM flows WHERE canonical_name='fixture-flow@2.0'",
                String.class)).isNull();
        assertThatThrownBy(() -> jdbc.update("UPDATE flows SET flow_yaml='changed' WHERE canonical_name='legacy-fixture@1.0'"))
                .hasMessageContaining("Cannot update published");
    }

    private DriverManagerDataSource database(String suffix) {
        String name = "worker_migration_" + suffix;
        var admin = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        new JdbcTemplate(admin).execute("CREATE DATABASE " + name);
        String url = "jdbc:postgresql://%s:%d/%s".formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(5432), name);
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** Экземпляр ведёт две истории: схему платформы — общий changelog, схему журнала — changelog журнала. */
    private void migrateRuntime(DriverManagerDataSource ds) throws Exception {
        migrate(ds, MASTER, new Contexts());
        ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase.migrateAudit(ds);
    }

    private void migrate(DriverManagerDataSource ds, String changelog, Contexts contexts) throws Exception {
        try (var connection = ds.getConnection(); var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(changelog, resources, database).update(contexts);
        }
    }

    private void migrateBefore(DriverManagerDataSource ds, String changeset) throws Exception {
        String master;
        try (var input = getClass().getClassLoader().getResourceAsStream(MASTER)) {
            assertThat(input).isNotNull();
            master = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        String include = "  - include:\n      file: db/changelog/" + changeset + "\n";
        assertThat(master).contains(include);
        String prior = "prior.yaml";
        Files.writeString(previousVolume.resolve(prior), master.substring(0, master.indexOf(include)));
        try (var connection = ds.getConnection(); var resources = new CompositeResourceAccessor(
                new DirectoryResourceAccessor(previousVolume), new ClassLoaderResourceAccessor())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(prior, resources, database).update(new Contexts());
        }
    }

    private GateBinding seedCurrentGateBinding(JdbcTemplate jdbc, String adapterId, String secretRef) {
        UUID projectId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO projects(id,name,status,created_at,updated_at,team_id)
                VALUES (?, 'Fixture', 'ACTIVE', now(), now(), '00000000-0000-0000-0000-000000000001')
                """, projectId);
        jdbc.update("""
                INSERT INTO external_adapter_config(id,project_id,provider_type,display_name,active_display_name,
                    config_yaml,config_sha256,secret_ref,status,created_at,updated_at)
                VALUES (?, ?, 'fixture', 'Fixture', 'Fixture', 'name: fixture', ?, ?, 'ACTIVE', now(), now())
                """, adapterId, projectId, "a".repeat(64), secretRef);
        insertWorker(jdbc, "gate-owner", false);
        UUID runId = UUID.randomUUID();
        insertRun(jdbc, runId, "gate-owner", projectId);
        UUID nodeExecutionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at)
                VALUES (?, ?, 'build', 'external_gate', 1, 'WAITING_GATE', now())
                """, nodeExecutionId, runId);
        UUID bindingId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO run_external_gate_binding(id,run_id,node_id,adapter_id,config_yaml,config_sha256,
                    binding_source,bound_at)
                VALUES (?, ?, 'build', ?, 'name: fixture', ?, 'USER_SELECTED', now())
                """, bindingId, runId, adapterId, "a".repeat(64));
        return new GateBinding(runId, nodeExecutionId, bindingId);
    }

    private record GateBinding(UUID runId, UUID nodeExecutionId, UUID bindingId) {}

    private String seed(DriverManagerDataSource ds, JdbcTemplate jdbc) {
        assertThat(tableNames(jdbc)).containsExactlyInAnyOrderElementsOf(oldTableInventory());
        String ref = secretStore(jdbc, "external_gate_secrets").store(TEST_SECRET);
        new ResourceDatabasePopulator(new ClassPathResource("db/fixtures/worker-execution-v2-pre-cutover.sql")).execute(ds);
        assertThat(jdbc.queryForObject("SELECT secret_ref FROM external_adapter_config", String.class)).isEqualTo(ref);
        jdbc.update("UPDATE runs SET workspace_root=? WHERE status='WAITING_GATE'",
                previousVolume.resolve("workspace/run").toString());
        jdbc.update("UPDATE benchmark_case_evidence SET root_path=?", previousVolume.resolve("evidence/benchmark").toString());
        assertThat(snapshot(jdbc, CLEARED)).allSatisfy((table, rows) -> assertThat(rows).as(table).isNotEmpty());
        assertThat(snapshot(jdbc, KEPT)).allSatisfy((table, rows) -> assertThat(rows).as(table).isNotEmpty());
        assertThat(jdbc.queryForList("SELECT status FROM runs ORDER BY status", String.class))
                .containsExactly("QUEUED", "RUNNING", "SUCCEEDED", "WAITING_GATE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_schedules WHERE status='ACTIVE' AND queue_one_pending AND last_run_id IS NOT NULL", Integer.class))
                .isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM projects WHERE last_run_id IS NOT NULL", Integer.class)).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM publication_requests WHERE status='PUBLISHING'", Integer.class)).isPositive();
        return ref;
    }

    private EncryptedDbSecretStore secretStore(JdbcTemplate jdbc, String table) {
        return new EncryptedDbSecretStore(new SecretStoreRepository() {
            @Override
            public SecretStoreEntry save(SecretStoreEntry entity) {
                jdbc.update("INSERT INTO " + table + "(id, ciphertext, created_at) VALUES (?, ?, ?)",
                        entity.getId(), entity.getCiphertext(), Timestamp.from(entity.getCreatedAt()));
                return entity;
            }

            @Override
            public Optional<SecretStoreEntry> findById(UUID id) {
                return jdbc.query("SELECT ciphertext, created_at FROM " + table + " WHERE id=?", (rs, row) ->
                        SecretStoreEntry.builder().id(id).ciphertext(rs.getString(1))
                                .createdAt(rs.getTimestamp(2).toInstant()).build(), id).stream().findFirst();
            }

            @Override
            public void deleteById(UUID id) {
                jdbc.update("DELETE FROM " + table + " WHERE id=?", id);
            }
        }, TEST_KEY);
    }

    private void installMarkerFault(JdbcTemplate jdbc) {
        jdbc.execute("""
                CREATE FUNCTION fail_before_cutover_marker() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.setting_key = '_internal.worker_execution_v2_cutover' THEN
                        IF EXISTS (SELECT 1 FROM runs)
                            OR EXISTS (SELECT 1 FROM server_metric_samples)
                            OR EXISTS (SELECT 1 FROM run_schedules WHERE last_run_id IS NOT NULL OR status <> 'PAUSED')
                            OR EXISTS (SELECT 1 FROM projects WHERE last_run_id IS NOT NULL) THEN
                            RAISE EXCEPTION 'fixture found marker insert before cleanup';
                        END IF;
                        RAISE EXCEPTION 'worker-v2 fixture failure before cutover marker';
                    END IF;
                    RETURN NEW;
                END
                $$
                """);
        jdbc.execute("""
                CREATE TRIGGER fail_before_cutover_marker BEFORE INSERT ON system_settings
                FOR EACH ROW EXECUTE FUNCTION fail_before_cutover_marker()
                """);
    }

    private List<String> oldTableInventory() {
        var tables = new ArrayList<>(CLEARED);
        tables.addAll(KEPT);
        tables.addAll(CHANGELOG);
        assertThat(tables).hasSize(68).doesNotHaveDuplicates();
        return tables;
    }

    private List<String> tableNames(JdbcTemplate jdbc) {
        return jdbc.queryForList("SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename", String.class);
    }

    private Map<String, List<String>> snapshot(JdbcTemplate jdbc, List<String> tables) {
        var rows = new LinkedHashMap<String, List<String>>();
        for (String table : tables) {
            rows.put(table, jdbc.queryForList("SELECT to_jsonb(t)::text FROM " + table + " t ORDER BY 1", String.class));
        }
        return rows;
    }

    private Map<String, List<String>> keptDefinitions(JdbcTemplate jdbc) {
        boolean upgraded = tableNames(jdbc).contains("secret_store_entries");
        var tables = KEPT.stream().map(table -> upgraded && table.equals("external_gate_secrets")
                ? "secret_store_entries" : table).toList();
        var rows = snapshot(jdbc, tables);
        if (upgraded) {
            rows.put("external_gate_secrets", rows.remove("secret_store_entries"));
        }
        for (var entry : Map.of("scm_providers", "api_token", "outbound_hook", "token",
                "mcp_server_secrets", "secret_value").entrySet()) {
            String table = entry.getKey();
            rows.put(table, jdbc.queryForList(
                    "SELECT (to_jsonb(t) - ARRAY['" + entry.getValue() + "','secret_ref'])::text FROM "
                            + table + " t ORDER BY 1", String.class));
            if (upgraded) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE secret_ref IS NOT NULL",
                        Integer.class)).isZero();
            }
        }
        rows.put("publication_jobs", jdbc.queryForList(
                "SELECT (to_jsonb(t) - 'git_preparation_json')::text FROM publication_jobs t ORDER BY 1", String.class));
        rows.put("external_adapter_config", jdbc.queryForList("""
                SELECT (to_jsonb(t) - 'poll_interval_seconds')::text
                FROM external_adapter_config t ORDER BY 1
                """, String.class));
        rows.put("projects", jdbc.queryForList(
                "SELECT (to_jsonb(t) - 'last_run_id')::text FROM projects t ORDER BY 1", String.class));
        rows.put("run_schedules", jdbc.queryForList("""
                SELECT (to_jsonb(t) - ARRAY['status','queue_one_pending','last_run_id','last_run_status',
                    'last_fire_at','next_fire_at','last_launch_error_code','last_launch_error_message','pending_fire_at'])::text
                FROM run_schedules t ORDER BY 1
                """, String.class));
        rows.put("system_settings", jdbc.queryForList("""
                SELECT to_jsonb(t)::text FROM system_settings t WHERE setting_key NOT IN (?, ?, ?) ORDER BY 1
                """, String.class, CUTOVER_SETTING, SCHEMA_SETTING, COMPATIBILITY_SETTING));
        return rows;
    }

    private List<String> foreignKeys(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT conrelid::regclass || ':' || conname || ':' || pg_get_constraintdef(oid)
                FROM pg_constraint WHERE contype='f' AND connamespace='public'::regnamespace ORDER BY 1
                """, String.class);
    }

    private List<String> setting(JdbcTemplate jdbc, String key) {
        return jdbc.queryForList("SELECT setting_value FROM system_settings WHERE setting_key=?", String.class, key);
    }

    private void assertEmpty(JdbcTemplate jdbc, List<String> tables) {
        for (String table : tables) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
        }
    }

    private void assertUnlocked(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT locked FROM databasechangeloglock WHERE id=1", Boolean.class)).isFalse();
    }

    private void assertRuntimeReferencesReset(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM projects WHERE last_run_id IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM run_schedules WHERE status <> 'PAUSED' OR queue_one_pending
                    OR last_run_id IS NOT NULL OR last_run_status IS NOT NULL OR last_fire_at IS NOT NULL OR next_fire_at IS NOT NULL
                    OR last_launch_error_code IS NOT NULL OR last_launch_error_message IS NOT NULL
                """, Integer.class)).isZero();
    }

    private Map<String, String> seedPreviousFiles() throws Exception {
        for (String name : List.of(".catalog-repo/mirror/skills/review/1/SKILL.md", "workspace/run/output.txt",
                "evidence/benchmark/result.json", "chat/conversation/history.json", "acp/session/scoped-state.json",
                "tmp/upload.bin")) {
            Path path = previousVolume.resolve(name);
            Files.createDirectories(path.getParent());
            Files.write(path, ("prior " + name + "\r\n" + '\0').getBytes(StandardCharsets.UTF_8));
        }
        return fileHashes();
    }

    private Map<String, String> fileHashes() throws Exception {
        var hashes = new TreeMap<String, String>();
        try (var paths = Files.walk(previousVolume)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                hashes.put(previousVolume.relativize(path).toString(), ChecksumUtil.sha256(Files.readAllBytes(path)));
            }
        }
        return hashes;
    }

    private void assertClusterSchema(JdbcTemplate jdbc, String settingsRevision) {
        assertThat(setting(jdbc, COMPATIBILITY_SETTING)).containsExactly("1");
        var expectedTables = new ArrayList<>(oldTableInventory());
        expectedTables.remove("server_metric_samples");
        expectedTables.add("worker_metric_samples");
        expectedTables.remove("external_gate_secrets");
        expectedTables.add("secret_store_entries");
        expectedTables.addAll(ADDED);
        expectedTables.addAll(AUDIT_HISTORY);
        assertThat(tableNames(jdbc)).containsExactlyInAnyOrderElementsOf(expectedTables);
        assertThat(jdbc.queryForList("SELECT tablename FROM pg_tables WHERE schemaname='audit' ORDER BY tablename", String.class))
                .containsExactlyElementsOf(AUDIT_TABLES);
        assertThat(setting(jdbc, CUTOVER_SETTING)).containsExactly("1");
        assertThat(setting(jdbc, SCHEMA_SETTING)).containsExactly("1");
        assertThat(setting(jdbc, REVISION_SETTING)).containsExactly(settingsRevision);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_schedules WHERE pending_fire_at IS NOT NULL", Integer.class))
                .isZero();
        assertThat(jdbc.queryForList("""
                SELECT table_name || '.' || column_name || ':' || udt_name || ':' || is_nullable
                       || coalesce(':' || character_maximum_length, '')
                FROM information_schema.columns WHERE table_schema='public'
                """, String.class)).contains(
                "runs.worker_id:varchar:NO:160", "runs.pending_gate_id:uuid:YES",
                "assistant_conversations.worker_id:varchar:YES:160", "assistant_conversations.bound_run_id:uuid:YES",
                "benchmark_run_cases.worker_id:varchar:NO:160", "run_repositories.push_expected_remote_sha:varchar:YES:64",
                "idempotency_keys.response_status:int4:YES", "idempotency_keys.response_json:jsonb:YES",
                "idempotency_keys.actor_user_id:uuid:YES",
                "external_gate_execution.callback_result_json:text:YES", "worker_metric_samples.worker_id:varchar:NO:160",
                "worker_metric_samples.incarnation_id:uuid:NO", "run_schedules.pending_fire_at:timestamptz:YES");
        assertThat(jdbc.queryForList("""
                SELECT table_name || '.' || column_name || ':' || udt_name || ':' || is_nullable
                       || coalesce(':' || character_maximum_length, '')
                FROM information_schema.columns WHERE table_schema='public' AND table_name IN
                    ('run_workers','run_input_files','workspace_cleanup_jobs','agent_model_catalog','run_read_revisions')
                """, String.class)).containsExactlyInAnyOrder(
                "run_workers.worker_id:varchar:NO:160", "run_workers.incarnation_id:uuid:NO",
                "run_workers.endpoint_uri:text:NO", "run_workers.state:varchar:NO:20",
                "run_workers.last_heartbeat_at:timestamptz:NO", "run_workers.capacity:int4:NO",
                "run_workers.workspace_root:text:NO", "run_workers.execution_profile_key:varchar:NO:255",
                "run_workers.settings_applied_revision:int8:NO", "run_workers.schedule_leader:bool:NO",
                "run_workers.settings_apply_json:text:YES",
                "run_workers.workspace_binding_id:uuid:YES", "run_workers.operator_shutdown_requested_at:timestamptz:YES",
                "run_workers.operator_shutdown_requested_by:varchar:YES:128",
                "run_workers.operator_shutdown_completed_at:timestamptz:YES",
                "run_workers.platform_shutdown_started_at:timestamptz:YES", "run_workers.recovery_problem_json:text:YES",
                "run_workers.recovery_confirmations_json:text:YES",
                "run_input_files.run_id:uuid:NO", "run_input_files.source_id:uuid:NO", "run_input_files.file_no:int4:NO",
                "run_input_files.gate_id:uuid:YES", "run_input_files.file_name:varchar:NO:1024", "run_input_files.content:bytea:NO",
                "workspace_cleanup_jobs.worker_id:varchar:NO:160", "workspace_cleanup_jobs.target_kind:varchar:NO:32",
                "workspace_cleanup_jobs.target_key:varchar:NO:512", "workspace_cleanup_jobs.path:text:NO",
                "workspace_cleanup_jobs.last_error:text:YES", "workspace_cleanup_jobs.enqueued_at:timestamptz:YES",
                "agent_model_catalog.profile_key:varchar:NO:255",
                "agent_model_catalog.catalog_revision:int8:NO", "agent_model_catalog.snapshot_json:text:YES",
                "agent_model_catalog.refresh_json:text:YES", "agent_model_catalog.configuration_revision:int8:NO",
                "run_read_revisions.run_id:uuid:NO", "run_read_revisions.project_id:uuid:NO",
                "run_read_revisions.revision:int8:NO", "run_read_revisions.read_state_json:text:NO");
        assertConstraint(jdbc, "run_workers", "PRIMARY KEY (worker_id)");
        assertConstraint(jdbc, "agent_model_catalog", "PRIMARY KEY (profile_key)");
        assertConstraint(jdbc, "run_input_files", "PRIMARY KEY (run_id, source_id, file_no)");
        assertConstraint(jdbc, "workspace_cleanup_jobs", "PRIMARY KEY (worker_id, target_kind, target_key)");
        assertConstraint(jdbc, "runs", "FOREIGN KEY (worker_id) REFERENCES run_workers(worker_id)");
        assertConstraint(jdbc, "runs", "FOREIGN KEY (pending_gate_id) REFERENCES gate_instances(id) ON DELETE SET NULL");
        assertConstraint(jdbc, "assistant_conversations", "FOREIGN KEY (worker_id) REFERENCES run_workers(worker_id)");
        assertConstraint(jdbc, "benchmark_run_cases", "FOREIGN KEY (worker_id) REFERENCES run_workers(worker_id)");
        assertConstraint(jdbc, "run_input_files", "FOREIGN KEY (run_id) REFERENCES runs(id) ON DELETE CASCADE");
        assertConstraint(jdbc, "run_input_files", "FOREIGN KEY (gate_id) REFERENCES gate_instances(id) ON DELETE CASCADE");
        assertConstraint(jdbc, "workspace_cleanup_jobs", "FOREIGN KEY (worker_id) REFERENCES run_workers(worker_id)");
        assertConstraint(jdbc, "assistant_conversations", "CHECK (((bound_run_id IS NULL) OR (worker_id IS NOT NULL)))");
        assertThat(foreignKeys(jdbc)).noneMatch(fk -> fk.startsWith("worker_metric_samples:")
                || fk.contains("FOREIGN KEY (bound_run_id)"));
        assertIndex(jdbc, "uq_worker_schedule_leader", "UNIQUE INDEX", "(schedule_leader) WHERE schedule_leader");
        assertThat(jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE schemaname='public'", String.class))
                .doesNotContain("uq_worker_catalog_owner");
        assertIndex(jdbc, "idx_runs_worker_dispatch", "INDEX", "(worker_id, status, created_at)");
        assertIndex(jdbc, "idx_worker_metrics_worker_time", "INDEX", "(worker_id, captured_at");
        assertIndex(jdbc, "idx_run_input_files_gate", "INDEX", "(gate_id)");
        assertIndex(jdbc, "idx_idempotency_completed_at", "INDEX", "(completed_at, id)");
        assertThat(jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE schemaname='public'", String.class))
                .doesNotContain("idx_server_metric_samples_captured_at");
    }

    private void assertConstraint(JdbcTemplate jdbc, String table, String expected) {
        assertThat(jdbc.queryForList("""
                SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid=to_regclass(?)
                """, String.class, table)).as(table).contains(expected);
    }

    private void assertIndex(JdbcTemplate jdbc, String index, String kind, String columns) {
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE schemaname='public' AND indexname=?",
                String.class, index)).contains(kind).contains(columns);
    }

    private void insertWorker(JdbcTemplate jdbc, String name, boolean leader) {
        jdbc.update("""
                INSERT INTO run_workers(worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                                        capacity, workspace_root, execution_profile_key, schedule_leader)
                VALUES (?, ?, 'http://worker.invalid', 'READY', now(), 3, '/fixture', 'example', ?)
                """, name, UUID.randomUUID(), leader);
    }

    private void insertRun(JdbcTemplate jdbc, UUID id, String worker) {
        insertRun(jdbc, id, worker, UUID.randomUUID());
    }

    private void insertRun(JdbcTemplate jdbc, UUID id, String worker, UUID projectId) {
        jdbc.update("""
                INSERT INTO runs(id, project_id, target_branch, flow_canonical_name, flow_snapshot_json, status,
                    current_node_id, feature_request, created_by, created_at, work_branch, gate_mode, launch_source, worker_id)
                VALUES (?, ?, 'main', 'fixture@1', '{}', 'QUEUED', 'build', 'fixture', 'fixture', now(), 'work',
                    'REQUIRE_ALL_GATES', 'RUN_CONSOLE', ?)
                """, id, projectId, worker);
    }

    private void verifyRunRelationships(JdbcTemplate jdbc, UUID runId) {
        UUID execution = UUID.randomUUID();
        UUID gate = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, 'review', 'human_input', 1, 'WAITING_GATE', now())
                """, execution, runId);
        jdbc.update("""
                INSERT INTO gate_instances(id, run_id, node_execution_id, node_id, gate_kind, status, opened_at)
                VALUES (?, ?, ?, 'review', 'HUMAN_INPUT', 'AWAITING_INPUT', now())
                """, gate, runId, execution);
        jdbc.update("UPDATE runs SET pending_gate_id=? WHERE id=?", gate, runId);
        byte[] bytes = {0, 10, 13, -1};
        jdbc.update("INSERT INTO run_input_files VALUES (?, ?, 0, ?, 'gate.bin', ?)", runId, gate, gate, bytes);
        jdbc.update("INSERT INTO run_input_files VALUES (?, ?, 0, NULL, 'run.bin', ?)", runId, runId, bytes);
        assertThat(jdbc.queryForObject("SELECT content FROM run_input_files WHERE gate_id=?", byte[].class, gate))
                .isEqualTo(bytes);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO run_input_files VALUES (?, ?, 0, NULL, 'wrong.bin', ?)",
                runId, UUID.randomUUID(), bytes)).isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("DELETE FROM gate_instances WHERE id=?", gate);
        assertThat(jdbc.queryForObject("SELECT pending_gate_id FROM runs WHERE id=?", UUID.class, runId)).isNull();
        assertThat(jdbc.queryForList("SELECT file_name FROM run_input_files", String.class)).containsExactly("run.bin");
    }
}
