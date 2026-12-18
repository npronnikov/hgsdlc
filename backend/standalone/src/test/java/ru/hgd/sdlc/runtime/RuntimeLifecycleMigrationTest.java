package ru.hgd.sdlc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class RuntimeLifecycleMigrationTest {
    @TempDir
    Path tempDir;

    @Test
    void reviewMigrationCreatesTablesWithoutDuplicatingAssigneeRole() throws Exception {
        withCurrentSchema(jdbc -> {
            for (String table : java.util.List.of("gate_review_cycles", "gate_review_slots", "gate_review_comments", "gate_review_replies")) {
                assertEquals(1, jdbc.queryForObject(
                        "select count(*) from information_schema.tables where lower(table_name) = ?",
                        Integer.class, table));
            }
            assertEquals(1, jdbc.queryForObject(
                    "select count(*) from information_schema.columns where lower(table_name) = 'gate_instances' and lower(column_name) = 'assignee_role'",
                    Integer.class));
        });
    }

    @Test
    void strategyColumnsAreAbsentFromAppliedSchema() throws Exception {
        withCurrentSchema(jdbc -> assertEquals(0, jdbc.queryForObject(
                """
                select count(*) from information_schema.columns
                where lower(table_name) in ('runs', 'run_schedules')
                  and lower(column_name) = 'pr_commit_strategy'
                """,
                Integer.class)));
    }

    @Test
    void legacyGateChatTableIsAbsentFromAppliedSchema() throws Exception {
        withCurrentSchema(jdbc -> assertEquals(0, jdbc.queryForObject(
                "select count(*) from information_schema.tables where lower(table_name) = 'gate_chat_messages'",
                Integer.class)));
    }

    @Test
    void strategyRemovalMigrationKeepsScheduleDefinitions() throws Exception {
        try (var connection = java.sql.DriverManager.getConnection(
                "jdbc:h2:mem:strategy_upgrade_" + UUID.randomUUID() + ";MODE=PostgreSQL", "sa", "")) {
            UUID scheduleId = UUID.randomUUID();
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE runs (id UUID PRIMARY KEY, pr_commit_strategy VARCHAR(32))");
                statement.execute("CREATE TABLE run_schedules (id UUID PRIMARY KEY, pr_commit_strategy VARCHAR(32))");
            }
            try (var insert = connection.prepareStatement(
                    "INSERT INTO run_schedules (id, pr_commit_strategy) VALUES (?, 'SQUASH')")) {
                insert.setObject(1, scheduleId);
                insert.executeUpdate();
            }

            var database = liquibase.database.DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            try (var resources = new liquibase.resource.ClassLoaderResourceAccessor()) {
                var migration = new liquibase.Liquibase("db/changelog/107-remove-pr-commit-strategy.sql", resources, database);
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
            }

            try (var statement = connection.createStatement()) {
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
    void reviewMigrationUpgradesExistingSchemaAndReapplyIsIdempotent() throws Exception {
        String master;
        try (var resource = getClass().getClassLoader().getResourceAsStream("db/changelog/db.changelog-before-cluster.yaml")) {
            master = new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String prior = master.replace("  - include:\n      file: db/changelog/103-gate-role-review.sql\n", "")
                .replace("  - include:\n      file: db/changelog/104-gate-discussion-replies.sql\n", "")
                .replace("  - include:\n      file: db/changelog/105-gate-general-discussions.sql\n", "")
                .replace("  - include:\n      file: db/changelog/136-run-artifact-review-comments.sql\n", "");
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
                var migration = new liquibase.Liquibase("db/changelog/db.changelog-master.yaml", resources, database);
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                try (var statement = connection.createStatement()) {
                    for (String table : java.util.List.of("gate_review_cycles", "gate_review_slots", "gate_review_comments", "gate_review_replies")) {
                        try (var result = statement.executeQuery("select count(*) from " + table)) {
                            assertTrue(result.next());
                            assertEquals(0, result.getInt(1));
                        }
                    }
                    try (var result = statement.executeQuery("""
                            select count(*) from information_schema.columns
                            where lower(table_name) = 'gate_instances' and lower(column_name) = 'assignee_role'
                            """)) {
                        assertTrue(result.next());
                        assertEquals(1, result.getInt(1));
                    }
                }
            }
        }
    }

    @Test
    void generalDiscussionMigrationEnforcesCompleteContextAndPreservesCurrentDiscussionsOnReapply() throws Exception {
        String master;
        try (var resource = getClass().getClassLoader().getResourceAsStream("db/changelog/db.changelog-before-cluster.yaml")) {
            master = new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        java.nio.file.Files.writeString(tempDir.resolve("before-general.yaml"),
                master.replace("  - include:\n      file: db/changelog/105-gate-general-discussions.sql\n", "")
                        .replace("  - include:\n      file: db/changelog/136-run-artifact-review-comments.sql\n", ""));
        try (var connection = java.sql.DriverManager.getConnection(
                "jdbc:h2:mem:general_upgrade_" + UUID.randomUUID() + ";MODE=PostgreSQL", "sa", "")) {
            var database = liquibase.database.DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(connection));
            try (var resources = new liquibase.resource.CompositeResourceAccessor(
                    new liquibase.resource.DirectoryResourceAccessor(tempDir), new liquibase.resource.ClassLoaderResourceAccessor())) {
                new liquibase.Liquibase("before-general.yaml", resources, database)
                        .update(new liquibase.Contexts(), new liquibase.LabelExpression());
                var migration = new liquibase.Liquibase("db/changelog/db.changelog-master.yaml", resources, database);
                migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("""
                            insert into run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,
                                capacity,workspace_root,execution_profile_key)
                            values('review-owner',random_uuid(),'http://worker.invalid','READY',current_timestamp,1,'/fixture','fixture')
                            """);
                    statement.executeUpdate("""
                            insert into runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                                current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,
                                worker_id,checkpoint_mode)
                            values('00000000-0000-0000-0000-000000000003',random_uuid(),'main','fixture@1','{}','WAITING_GATE',
                                'approval','fixture','test',current_timestamp,'work','REQUIRE_ALL_GATES','RUN_CONSOLE',
                                'review-owner','PER_ATTEMPT')
                            """);
                    statement.executeUpdate("""
                            insert into node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at)
                            values('00000000-0000-0000-0000-000000000004','00000000-0000-0000-0000-000000000003',
                                'approval','human_approval',1,'WAITING_GATE',current_timestamp)
                            """);
                    statement.executeUpdate("""
                            insert into gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,opened_at)
                            values('00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000003',
                            '00000000-0000-0000-0000-000000000004','approval',
                            'HUMAN_APPROVAL','AWAITING_ASSIGNEE_DECISION',current_timestamp)
                            """);
                    statement.executeUpdate("""
                            insert into gate_review_comments(id,gate_id,author_user_id,author_username,author_role,
                            context_type,repository_alias,file_path,diff_side,base_sha,head_sha,start_line,start_column,end_line,end_column,
                            selected_text,body,created_at,client_request_id)
                            values('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001',
                            random_uuid(),'code-author','QA','CODE','api','main.java','HEAD',repeat('a',40),repeat('b',40),
                            1,1,1,5,'code','code feedback',current_timestamp,random_uuid())
                            """);
                    statement.executeUpdate("""
                            insert into gate_review_replies(id,gate_id,root_comment_id,author_user_id,author_username,
                            author_role,body,created_at,client_request_id)
                            values(random_uuid(),'00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000002',
                            random_uuid(),'reply-author','SA','code reply',current_timestamp,random_uuid())
                            """);
                    migration.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                    try (var row = statement.executeQuery("select repository_alias,file_path,selected_text,body from gate_review_comments")) {
                        assertTrue(row.next()); assertEquals("api", row.getString(1)); assertEquals("main.java", row.getString(2));
                        assertEquals("code", row.getString(3)); assertEquals("code feedback", row.getString(4)); assertFalse(row.next());
                    }
                    try (var row = statement.executeQuery("select body from gate_review_replies")) {
                        assertTrue(row.next()); assertEquals("code reply", row.getString(1)); assertFalse(row.next());
                    }
                    statement.executeUpdate("""
                            insert into gate_review_comments(id,gate_id,author_user_id,author_username,author_role,context_type,body,created_at,client_request_id)
                            values(random_uuid(),'00000000-0000-0000-0000-000000000001',random_uuid(),'general-author','QA','GENERAL',
                            'general feedback',current_timestamp,random_uuid())
                            """);
                    assertThrows(java.sql.SQLException.class, () -> statement.executeUpdate(
                            "update gate_review_comments set repository_alias = 'partial' where body = 'general feedback'"));
                    assertThrows(java.sql.SQLException.class, () -> statement.executeUpdate(
                            "update gate_review_comments set start_line = null where body = 'code feedback'"));
                }
            }
        }
    }

    @Test
    void multirepoMigrationCreatesRepositoryTables() throws Exception {
        withCurrentSchema(jdbc -> {
            UUID projectId = UUID.randomUUID();
            jdbc.update("""
                    insert into projects(id,name,status,created_at,updated_at,team_id)
                    values (?, 'Fixture', 'ACTIVE', current_timestamp, current_timestamp, '00000000-0000-0000-0000-000000000001')
                    """, projectId);
            jdbc.update("""
                    insert into project_repositories(id,project_id,alias,repo_url,default_branch,created_at,updated_at)
                    values (?, ?, 'main', 'https://example.invalid/repo.git', 'main', current_timestamp, current_timestamp)
                    """, UUID.randomUUID(), projectId);
            assertEquals(1, jdbc.queryForObject("select count(*) from project_repositories", Integer.class));
            assertEquals(0, jdbc.queryForObject("select count(*) from run_repositories", Integer.class));
        });
    }

    @Test
    void modelResolutionMigrationCreatesNullableRunColumn() throws Exception {
        withCurrentSchema(jdbc -> assertEquals("YES", jdbc.queryForObject(
                "select is_nullable from information_schema.columns where lower(table_name) = 'runs' and lower(column_name) = 'model_resolution_json'",
                String.class)));
    }

    private void withCurrentSchema(Consumer<JdbcTemplate> check) throws Exception {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:runtime_migration_" + UUID.randomUUID() + ";MODE=PostgreSQL", "sa", "");
        try (var connection = dataSource.getConnection()) {
            WorkerSchemaTestDatabase.migrate(dataSource);
            check.accept(new JdbcTemplate(dataSource));
        }
    }

}
