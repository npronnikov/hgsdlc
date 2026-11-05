package ru.hgd.sdlc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RuntimeLifecycleMigrationTest extends RuntimeIntegrationTestBase {
    @Autowired
    private RuntimeCommandService runtimeCommandService;

    @Autowired
    private RunStateTxService runStateTxService;

    @Autowired
    private ExecutionAuditEventRepository auditEventRepository;

    @Autowired
    private ExecutionNodeExecutionRepository nodeExecutionRepository;

    private String token;
    private Project project;
    private String terminalFlowCanonicalName;
    private String humanInputFlowCanonicalName;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
        terminalFlowCanonicalName = createPublishedFlow(
                "lifecycle-terminal-flow",
                terminalOnlyFlowYaml("lifecycle-terminal-flow"),
                "complete"
        ).getCanonicalName();
        humanInputFlowCanonicalName = createPublishedFlow(
                "lifecycle-human-input-flow",
                humanInputFlowYaml("lifecycle-human-input-flow"),
                "collect-input"
        ).getCanonicalName();
    }

    @Test
    void reviewMigrationCreatesTablesWithoutDuplicatingAssigneeRole() {
        for (String table : java.util.List.of("gate_review_cycles", "gate_review_slots", "gate_review_comments", "gate_review_replies")) {
            assertEquals(1, jdbcTemplate.queryForObject(
                    "select count(*) from information_schema.tables where lower(table_name) = ?",
                    Integer.class, table));
        }
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from information_schema.columns where lower(table_name) = 'gate_instances' and lower(column_name) = 'assignee_role'",
                Integer.class));
    }

    /**
     * Проверка против РЕАЛЬНОЙ схемы, которую подняла Liquibase из db.changelog-master.yaml:
     * strategyRemovalMigrationKeepsPopulatedRunsAndSchedules применяет 107 вручную и остался бы
     * зелёным, если бы include в master-чейнджлоге забыли (Hibernate в режиме validate лишнюю
     * колонку не замечает, приложение стартует как ни в чём не бывало).
     */

    /**
     * O01 (10.1): changeset 123 добавляет nullable last_launch_error_json —
     * legacy rows остаются валидны (NULL), колонка ровно одна в применённой схеме.
     */
    @Test
    void scheduleLaunchDiagnosticsColumnIsNullable() {
        assertEquals(1, jdbcTemplate.queryForObject(
                """
                select count(*) from information_schema.columns
                where lower(table_name) = 'run_schedules'
                  and lower(column_name) = 'last_launch_error_json'
                """,
                Integer.class));
        assertEquals("YES", jdbcTemplate.queryForObject(
                """
                select is_nullable from information_schema.columns
                where lower(table_name) = 'run_schedules'
                  and lower(column_name) = 'last_launch_error_json'
                """,
                String.class));
    }
    @Test
    void strategyColumnsAreAbsentFromAppliedSchema() {
        assertEquals(0, jdbcTemplate.queryForObject(
                """
                select count(*) from information_schema.columns
                where lower(table_name) in ('runs', 'run_schedules')
                  and lower(column_name) = 'pr_commit_strategy'
                """,
                Integer.class));
    }

    @Test
    void legacyGateChatTableIsAbsentFromAppliedSchema() {
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where lower(table_name) = 'gate_chat_messages'",
                Integer.class));
    }

    @Test
    void strategyRemovalMigrationKeepsPopulatedRunsAndSchedules() throws Exception {
        try (var connection = java.sql.DriverManager.getConnection(
                "jdbc:h2:mem:strategy_upgrade_" + UUID.randomUUID() + ";MODE=PostgreSQL", "sa", "")) {
            UUID runId = UUID.randomUUID();
            UUID scheduleId = UUID.randomUUID();
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE runs (id UUID PRIMARY KEY, pr_commit_strategy VARCHAR(32), launch_params_json CLOB)");
                statement.execute("CREATE TABLE run_schedules (id UUID PRIMARY KEY, pr_commit_strategy VARCHAR(32))");
            }
            try (var insert = connection.prepareStatement(
                    "INSERT INTO runs (id, pr_commit_strategy, launch_params_json) VALUES (?, 'SQUASH', ?)")) {
                insert.setObject(1, runId);
                insert.setString(2, "{\"featureRequest\":\"legacy\",\"prCommitStrategy\":\"squash\"}");
                insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement(
                    "INSERT INTO run_schedules (id, pr_commit_strategy) VALUES (?, 'SQUASH')")) {
                insert.setObject(1, scheduleId);
                insert.executeUpdate();
            }

            var database = liquibase.database.DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            try (var resources = new liquibase.resource.ClassLoaderResourceAccessor()) {
                new liquibase.Liquibase("db/changelog/107-remove-pr-commit-strategy.sql", resources, database)
                        .update(new liquibase.Contexts(), new liquibase.LabelExpression());
            }

            try (var statement = connection.createStatement()) {
                try (var run = statement.executeQuery("SELECT id, launch_params_json FROM runs")) {
                    assertTrue(run.next());
                    assertEquals(runId, run.getObject(1));
                    assertTrue(run.getString(2).contains("\"prCommitStrategy\""));
                    assertFalse(run.next());
                }
                try (var schedule = statement.executeQuery("SELECT id FROM run_schedules")) {
                    assertTrue(schedule.next());
                    assertEquals(scheduleId, schedule.getObject(1));
                    assertFalse(schedule.next());
                }
                try (var columns = statement.executeQuery("""
                        SELECT COUNT(*) FROM information_schema.columns
                        WHERE lower(table_name) IN ('runs', 'run_schedules')
                          AND lower(column_name) = 'pr_commit_strategy'
                        """)) {
                    assertTrue(columns.next());
                    assertEquals(0, columns.getInt(1));
                }
            }
        }
    }

    @Test
    void reviewMigrationUpgradesExistingSchemaAndPreservesOldGate() throws Exception {
        String master;
        try (var resource = getClass().getClassLoader().getResourceAsStream("db/changelog/db.changelog-master.yaml")) {
            master = new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String prior = master.replace("  - include:\n      file: db/changelog/103-gate-role-review.sql\n", "")
                .replace("  - include:\n      file: db/changelog/104-gate-discussion-replies.sql\n", "")
                .replace("  - include:\n      file: db/changelog/105-gate-general-discussions.sql\n", "");
        java.nio.file.Files.writeString(tempDir.resolve("prior.yaml"), prior);
        try (var connection = java.sql.DriverManager.getConnection(
                "jdbc:h2:mem:review_upgrade_" + UUID.randomUUID() + ";MODE=PostgreSQL", "sa", "")) {
            var database = liquibase.database.DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            try (var resources = new liquibase.resource.CompositeResourceAccessor(
                    new liquibase.resource.DirectoryResourceAccessor(tempDir),
                    new liquibase.resource.ClassLoaderResourceAccessor())) {
                new liquibase.Liquibase("prior.yaml", resources, database)
                        .update(new liquibase.Contexts(), new liquibase.LabelExpression());
                UUID legacyGate = UUID.randomUUID();
                try (var insert = connection.prepareStatement("""
                        insert into gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,assignee_role,opened_at)
                        values(?,?,?,?,?,?,?,?)
                        """)) {
                    insert.setObject(1, legacyGate);
                    insert.setObject(2, UUID.randomUUID());
                    insert.setObject(3, UUID.randomUUID());
                    insert.setString(4, "old-gate");
                    insert.setString(5, "HUMAN_APPROVAL");
                    insert.setString(6, "AWAITING_DECISION");
                    insert.setString(7, "PRODUCT_OWNER");
                    insert.setObject(8, java.time.OffsetDateTime.now());
                    insert.executeUpdate();
                }
                new liquibase.Liquibase("db/changelog/db.changelog-master.yaml", resources, database)
                        .update(new liquibase.Contexts(), new liquibase.LabelExpression());
                try (var statement = connection.createStatement()) {
                    for (String table : java.util.List.of("gate_review_cycles", "gate_review_slots", "gate_review_comments", "gate_review_replies")) {
                        try (var result = statement.executeQuery("select count(*) from " + table)) {
                            assertTrue(result.next());
                            assertEquals(0, result.getInt(1));
                        }
                    }
                    try (var result = statement.executeQuery("select status,assignee_role from gate_instances")) {
                        assertTrue(result.next());
                        assertEquals("AWAITING_DECISION", result.getString(1));
                        assertEquals("PRODUCT_OWNER", result.getString(2));
                        assertFalse(result.next());
                    }
                }
            }
        }
    }

    @Test
    void generalDiscussionMigrationPreservesCodeRootsAndRepliesAndEnforcesCompleteContext() throws Exception {
        String master;
        try (var resource = getClass().getClassLoader().getResourceAsStream("db/changelog/db.changelog-master.yaml")) {
            master = new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        java.nio.file.Files.writeString(tempDir.resolve("before-general.yaml"),
                master.replace("  - include:\n      file: db/changelog/105-gate-general-discussions.sql\n", ""));
        try (var connection = java.sql.DriverManager.getConnection(
                "jdbc:h2:mem:general_upgrade_" + UUID.randomUUID() + ";MODE=PostgreSQL", "sa", "")) {
            var database = liquibase.database.DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            try (var resources = new liquibase.resource.CompositeResourceAccessor(
                    new liquibase.resource.DirectoryResourceAccessor(tempDir), new liquibase.resource.ClassLoaderResourceAccessor())) {
                new liquibase.Liquibase("before-general.yaml", resources, database)
                        .update(new liquibase.Contexts(), new liquibase.LabelExpression());
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("""
                            insert into gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,opened_at)
                            values('00000000-0000-0000-0000-000000000001',random_uuid(),random_uuid(),'approval',
                            'HUMAN_APPROVAL','AWAITING_ASSIGNEE_DECISION',current_timestamp)
                            """);
                    statement.executeUpdate("""
                            insert into gate_review_comments(id,gate_id,author_user_id,author_username,author_role,
                            repository_alias,file_path,diff_side,base_sha,head_sha,start_line,start_column,end_line,end_column,
                            selected_text,body,created_at,client_request_id)
                            values('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001',
                            random_uuid(),'legacy-author','QA','api','main.java','HEAD',repeat('a',40),repeat('b',40),
                            1,1,1,5,'code','legacy feedback',current_timestamp,random_uuid())
                            """);
                    statement.executeUpdate("""
                            insert into gate_review_replies(id,gate_id,root_comment_id,author_user_id,author_username,
                            author_role,body,created_at,client_request_id)
                            values(random_uuid(),'00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000002',
                            random_uuid(),'reply-author','SA','legacy reply',current_timestamp,random_uuid())
                            """);
                    new liquibase.Liquibase("db/changelog/db.changelog-master.yaml", resources, database)
                            .update(new liquibase.Contexts(), new liquibase.LabelExpression());
                    try (var row = statement.executeQuery("select repository_alias,file_path,selected_text,body from gate_review_comments")) {
                        assertTrue(row.next()); assertEquals("api", row.getString(1)); assertEquals("main.java", row.getString(2));
                        assertEquals("code", row.getString(3)); assertEquals("legacy feedback", row.getString(4)); assertFalse(row.next());
                    }
                    try (var row = statement.executeQuery("select body from gate_review_replies")) {
                        assertTrue(row.next()); assertEquals("legacy reply", row.getString(1)); assertFalse(row.next());
                    }
                    statement.executeUpdate("""
                            insert into gate_review_comments(id,gate_id,author_user_id,author_username,author_role,body,created_at,client_request_id)
                            values(random_uuid(),'00000000-0000-0000-0000-000000000001',random_uuid(),'general-author','QA',
                            'general feedback',current_timestamp,random_uuid())
                            """);
                    assertThrows(java.sql.SQLException.class, () -> statement.executeUpdate(
                            "update gate_review_comments set repository_alias = 'partial' where body = 'general feedback'"));
                    assertThrows(java.sql.SQLException.class, () -> statement.executeUpdate(
                            "update gate_review_comments set start_line = null where body = 'legacy feedback'"));
                }
            }
        }
    }

    @Test
    void multirepoMigrationCreatesRepositoryTables() {
        Integer projectRepositoryCount = jdbcTemplate.queryForObject(
                "select count(*) from project_repositories",
                Integer.class
        );
        Integer runRepositoryCount = jdbcTemplate.queryForObject(
                "select count(*) from run_repositories",
                Integer.class
        );

        assertEquals(1, projectRepositoryCount);
        assertEquals(0, runRepositoryCount);
    }

    @Test
    void modelResolutionMigrationCreatesNullableRunColumn() {
        String nullable = jdbcTemplate.queryForObject(
                "select is_nullable from information_schema.columns where lower(table_name) = 'runs' and lower(column_name) = 'model_resolution_json'",
                String.class
        );

        assertEquals("YES", nullable);
    }

    @Test
    void resumeRunStartsCreatedRunToCompletion() {
        RunEntity created = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Resume lifecycle run",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        assertEquals(RunStatus.CREATED, created.getStatus());

        runtimeCommandService.resumeRun(created.getId());
        RunEntity completed = waitForRunStatus(created.getId(), Duration.ofSeconds(10), RunStatus.COMPLETED);
        assertEquals(RunStatus.COMPLETED, completed.getStatus());
    }

    @Test
    void cancelRunCancelsCreatedRun() {
        RunEntity created = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Cancel lifecycle run",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        assertEquals(RunStatus.CREATED, created.getStatus());

        RunEntity cancelled = runtimeCommandService.cancelRun(created.getId(), null);
        assertEquals(RunStatus.CANCELLED, cancelled.getStatus());
    }

    @Test
    void recoverActiveRunsCrashesRunningRunAndOpenExecution() {
        RunEntity runningRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Crash running run during startup reconciliation",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        runStateTxService.markRunStarted(runningRun.getId(), Instant.now());
        NodeExecutionEntity runningExecution = nodeExecutionRepository.save(NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runningRun.getId())
                .nodeId(runningRun.getCurrentNodeId())
                .nodeKind("command")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build());

        runtimeCommandService.recoverActiveRuns();

        RunEntity crashedRun = runRepository.findById(runningRun.getId()).orElseThrow();
        assertEquals(RunStatus.CRASHED, crashedRun.getStatus());
        assertEquals("RUNTIME_CRASHED", crashedRun.getErrorCode());
        assertTrue(crashedRun.getErrorMessage().contains("backend restart"));
        assertTrue(crashedRun.getFinishedAt() != null);
        assertEquals(1, countRunCrashedEvents(runningRun.getId()));

        NodeExecutionEntity crashedExecution = nodeExecutionRepository.findById(runningExecution.getId()).orElseThrow();
        assertEquals(NodeExecutionStatus.CRASHED, crashedExecution.getStatus());
        assertTrue(crashedExecution.getFinishedAt() != null);
    }

    @Test
    void markRunCrashedSkipsRunAlreadyCrashedByParallelReconcile() {
        RunEntity runningRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Loser of parallel reconciliation race",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        runStateTxService.markRunStarted(runningRun.getId(), Instant.now());
        runtimeCommandService.recoverActiveRuns();

        // проигравший в гонке двух стартующих инстансов: ран уже CRASHED к моменту его
        // REQUIRES_NEW-перечитывания — толерантный skip, а не Conflict, роняющий старт бэкенда
        RunEntity result = runStateTxService.markRunCrashed(runningRun.getId(), "backend_restart_reconciliation");

        assertEquals(RunStatus.CRASHED, result.getStatus());
        assertEquals(1, countRunCrashedEvents(runningRun.getId()));
    }

    @Test
    void recoverActiveRunsLeavesWaitingGateAndMarksWaitingPublishFailed() {
        RunEntity waitingGateRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        humanInputFlowCanonicalName,
                        "Leave waiting gate run unchanged",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        runtimeCommandService.startRun(waitingGateRun.getId());
        waitForRunStatus(waitingGateRun.getId(), Duration.ofSeconds(10), RunStatus.WAITING_GATE);

        RunEntity waitingPublishRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        createProject(projectRepoUrl(project)).getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Leave waiting publish run unchanged",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        waitingPublishRun.setStatus(RunStatus.WAITING_PUBLISH);
        waitingPublishRun.setStartedAt(Instant.now());
        runRepository.save(waitingPublishRun);

        runtimeCommandService.recoverActiveRuns();

        RunEntity waitingAfterRecovery = runRepository.findById(waitingGateRun.getId()).orElseThrow();
        RunEntity waitingPublishAfterRecovery = runRepository.findById(waitingPublishRun.getId()).orElseThrow();
        assertEquals(RunStatus.WAITING_GATE, waitingAfterRecovery.getStatus());
        assertEquals(RunStatus.PUBLISH_FAILED, waitingPublishAfterRecovery.getStatus());
        assertEquals("PUBLISH_INTERRUPTED", waitingPublishAfterRecovery.getErrorCode());
        assertTrue(waitingPublishAfterRecovery.getErrorMessage().contains("backend restart"));
        assertEquals(0, countRunCrashedEvents(waitingGateRun.getId()));
        assertEquals(0, countRunCrashedEvents(waitingPublishRun.getId()));
    }

    @Test
    void recoverActiveRunsLeavesQueuedRunsForCapacityScheduler() {
        RunEntity queuedRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Queued run should survive restart reconciliation",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        queuedRun.setStatus(RunStatus.QUEUED);
        queuedRun.setQueuedReason("acp_capacity");
        queuedRun.setQueuedAt(Instant.parse("2026-07-16T10:00:00Z"));
        runRepository.save(queuedRun);

        runtimeCommandService.recoverActiveRuns();

        RunEntity afterRecovery = runRepository.findById(queuedRun.getId()).orElseThrow();
        assertEquals(RunStatus.QUEUED, afterRecovery.getStatus());
        assertEquals("acp_capacity", afterRecovery.getQueuedReason());
        assertEquals(0, countRunCrashedEvents(queuedRun.getId()));
    }

    @Test
    void recoverCrashedRunCreatesFreshExecutionAttempt() {
        RunEntity runningRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Recover crashed run manually",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        runStateTxService.markRunStarted(runningRun.getId(), Instant.now());
        NodeExecutionEntity runningExecution = nodeExecutionRepository.save(NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runningRun.getId())
                .nodeId(runningRun.getCurrentNodeId())
                .nodeKind("terminal")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build());
        runtimeCommandService.recoverActiveRuns();
        waitForRunStatus(runningRun.getId(), Duration.ofSeconds(10), RunStatus.CRASHED);

        runtimeCommandService.recoverCrashedRun(runningRun.getId(), null);

        RunEntity recoveredRun = waitForRunStatus(runningRun.getId(), Duration.ofSeconds(10), RunStatus.COMPLETED);
        assertEquals(RunStatus.COMPLETED, recoveredRun.getStatus());

        NodeExecutionEntity historicalExecution = nodeExecutionRepository.findById(runningExecution.getId()).orElseThrow();
        assertEquals(NodeExecutionStatus.CRASHED, historicalExecution.getStatus());
        long succeededExecutions = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runningRun.getId()).stream()
                .filter((execution) -> execution.getStatus() == NodeExecutionStatus.SUCCEEDED)
                .count();
        assertEquals(1, succeededExecutions);
    }

    @Test
    void createRunIsIdempotentByIdempotencyKey() throws Exception {
        String idempotencyKey = UUID.randomUUID().toString();
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", terminalFlowCanonicalName,
                "feature_request", "Idempotent lifecycle run",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        MvcResult firstResult = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        MvcResult secondResult = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode first = parseJson(readBody(firstResult));
        JsonNode second = parseJson(readBody(secondResult));
        assertEquals(first.path("data").path("run_id").asText(), second.path("data").path("run_id").asText());
        assertEquals(1, runRepository.findByProjectIdOrderByCreatedAtDesc(project.getId()).size());
    }

    @Test
    void createRunRejectsSecondActiveRunForSameProjectAndBranch() {
        runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "First active run",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );

        ConflictException ex = assertThrows(
                ConflictException.class,
                () -> runtimeCommandService.createRun(
                        new CreateRunCommand(
                                project.getId(),
                                "main",
                                terminalFlowCanonicalName,
                                "Second active run",
                                "run_console",
                                "isolated_attempt_sessions",
                                "local",
                                null,
                                null),
                        null
                )
        );
        assertTrue(ex.getMessage().contains("Cannot start run for target branch 'main'"));
        assertTrue(ex.getMessage().contains("status created"));
    }

    @Test
    void createRunConflictMessageIncludesBlockingRunStatus() {
        RunEntity publishFailedRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Publish failed run",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        publishFailedRun.setStatus(RunStatus.PUBLISH_FAILED);
        runRepository.save(publishFailedRun);

        ConflictException ex = assertThrows(
                ConflictException.class,
                () -> runtimeCommandService.createRun(
                        new CreateRunCommand(
                                project.getId(),
                                "main",
                                terminalFlowCanonicalName,
                                "Second run",
                                "run_console",
                                "isolated_attempt_sessions",
                                "local",
                                null,
                                null),
                        null
                )
        );
        assertTrue(ex.getMessage().contains("Cannot start run for target branch 'main'"));
        assertTrue(ex.getMessage().contains("blocking run " + publishFailedRun.getId()));
        assertTrue(ex.getMessage().contains("status publish_failed"));
        assertTrue(ex.getMessage().contains("Retry publish or cancel the blocking run"));
    }

    @Test
    void createRunIgnoresActiveBenchmarkRunsForConflictCheck() {
        // канонический createRun: миграции не используют model/env/launch-параметры
        runStateTxService.createRun(
                UUID.randomUUID(),
                project.getId(),
                "main",
                "benchmark:" + UUID.randomUUID() + ":a",
                "{}",
                null,
                RunLaunchSource.RUN_CONSOLE,
                AiSessionMode.ISOLATED_ATTEMPT_SESSIONS,
                null,
                RunPublishMode.LOCAL,
                "benchmark-work-branch",
                RunPublishStatus.SKIPPED,
                RunPublishStatus.SKIPPED,
                RunPublishStatus.SKIPPED,
                "complete",
                "Benchmark arm",
                null,
                null,
                "[]",
                tempDir.resolve("workspace").resolve("benchmark-arm").toString(),
                "benchmark-system",
                Instant.now(),
                RunGateMode.REQUIRE_ALL_GATES,
                false,
                false,
                null,
                null,
                null,
                null,
                null,
                java.util.Map.of()
        );

        RunEntity run = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Regular production run should still launch",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );

        assertEquals(RunStatus.CREATED, run.getStatus());
    }

    @Test
    void createRunIgnoresActiveDebugRunsForConflictCheck() {
        RunEntity debugRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Debug run",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null,
                        true
                ),
                null
        );
        assertTrue(debugRun.isDebugMode());

        RunEntity run = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Regular production run should still launch",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );

        assertEquals(RunStatus.CREATED, run.getStatus());
    }

    @Test
    void createDebugRunIgnoresActiveProductionRunsForConflictCheck() {
        RunEntity productionRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Production run",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null),
                null
        );
        assertFalse(productionRun.isDebugMode());

        RunEntity debugRun = runtimeCommandService.createRun(
                new CreateRunCommand(
                        project.getId(),
                        "main",
                        terminalFlowCanonicalName,
                        "Debug run should still launch",
                        "run_console",
                        "isolated_attempt_sessions",
                        "local",
                        null,
                        null,
                        true
                ),
                null
        );

        assertEquals(RunStatus.CREATED, debugRun.getStatus());
        assertTrue(debugRun.isDebugMode());
    }

    private long countRunCrashedEvents(UUID runId) {
        return auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter((event) -> "run_crashed".equals(event.getEventType()))
                .count();
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Lifecycle Terminal Flow
                description: Runtime lifecycle terminal flow
                status: published
                start_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String humanInputFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Lifecycle Human Input Flow
                description: Runtime lifecycle waiting gate flow
                status: published
                start_node_id: draft-input
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: draft-input
                    title: Draft Input
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "input draft" > details.md
                    produced_artifacts:
                      - scope: run
                        path: details.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: collect-input
                    on_failure:
                      transition: complete

                  - id: collect-input
                    title: Collect Input
                    type: human_input
                    execution_context:
                      - type: artifact_ref
                        node_id: draft-input
                        path: details.md
                        scope: run
                        required: true
                        modifiable: true
                        transfer_mode: by_ref
                    instruction: |
                      Provide details and submit.
                    produced_artifacts:
                      - scope: run
                        path: details.md
                        required: true
                    expected_mutations: []
                    on_submit:
                      transition: complete
                    on_rework:
                      transition: draft-input
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }
}
