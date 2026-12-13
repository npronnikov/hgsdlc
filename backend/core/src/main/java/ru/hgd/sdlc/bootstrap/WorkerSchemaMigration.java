package ru.hgd.sdlc.bootstrap;

import liquibase.change.Change;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.database.Database;
import liquibase.database.core.PostgresDatabase;
import liquibase.exception.DatabaseException;
import liquibase.exception.LiquibaseException;
import liquibase.database.jvm.JdbcConnection;
import liquibase.integration.spring.SpringLiquibase;
import liquibase.resource.ResourceAccessor;
import liquibase.sql.visitor.SqlVisitor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseProperties;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

@ImportAutoConfiguration(DataSourceAutoConfiguration.class)
@EnableConfigurationProperties(LiquibaseProperties.class)
class WorkerSchemaMigration {
    static final String MODE = "hgsdlc.schema-migrate-only";
    static final String TARGET = "hgsdlc.schema-target";
    static final String CUTOVER = "worker-v2-cutover";
    static final String SCHEMA = "worker-v2-schema";
    static final String CUTOVER_CHANGELOG = "db.changelog-worker-execution-v2-cutover.yaml";
    static final String SCHEMA_CHANGELOG = "db.changelog-worker-execution-v2.yaml";
    private static final String RUNTIME_CHANGELOG = "db.changelog-worker-execution-v2-runtime.yaml";

    private static class AtomicSchemaLiquibase extends SpringLiquibase {
        @Override
        protected Database createDatabase(Connection connection, ResourceAccessor resources) throws DatabaseException {
            var database = super.createDatabase(connection, resources);
            if (!(database instanceof PostgresDatabase)) {
                return database;
            }
            var postgres = new AtomicSchemaDatabase();
            postgres.setConnection(database.getConnection());
            postgres.setDefaultSchemaName(database.getDefaultSchemaName());
            postgres.setLiquibaseSchemaName(database.getLiquibaseSchemaName());
            postgres.setLiquibaseTablespaceName(database.getLiquibaseTablespaceName());
            postgres.setDatabaseChangeLogTableName(database.getDatabaseChangeLogTableName());
            postgres.setDatabaseChangeLogLockTableName(database.getDatabaseChangeLogLockTableName());
            return postgres;
        }
    }

    /** Liquibase 4.27 commits a transactional changeset before recording it. Keep v2 changes and receipts together. */
    private static final class AtomicSchemaDatabase extends PostgresDatabase {
        private boolean awaitingReceipt;

        @Override
        public void executeStatements(Change change, DatabaseChangeLog changelog, List<SqlVisitor> visitors)
                throws LiquibaseException {
            var set = change.getChangeSet();
            if (set.isRunInTransaction() && (set.getFilePath().endsWith("/138-worker-execution-v2-schema.sql")
                    || set.getFilePath().endsWith("/141-worker-execution-v2-compatibility.sql")
                    || set.getFilePath().endsWith("/143-worker-execution-v2-preserve-history.sql")
                    || set.getFilePath().endsWith("/144-worker-operator-shutdown.sql")
                    || set.getFilePath().endsWith("/145-unified-agent-model-catalog.sql")
                    || set.getFilePath().endsWith("/146-worker-operator-recovery.sql"))) {
                awaitingReceipt = true;
            }
            // A pre-fix DB2 could commit its SQL and then lose the Liquibase history row.
            boolean alreadyApplied = switch (set.getId()) {
                case "138-create-workspace-cleanup-jobs" -> hasExactCleanupTable();
                case "138-mark-worker-execution-v2-schema" -> schemaEffectExists("""
                        SELECT EXISTS (SELECT 1 FROM system_settings
                            WHERE setting_key='_internal.worker_execution_v2_schema'
                                AND setting_value='1' AND updated_by='system')
                        """);
                default -> false;
            };
            if (!alreadyApplied) {
                super.executeStatements(change, changelog, visitors);
            }
        }

        private boolean hasExactCleanupTable() throws DatabaseException {
            return schemaEffectExists("""
                    SELECT c.relkind='r' AND c.relpersistence='p' AND NOT c.relrowsecurity
                        AND (SELECT array_agg(attname || ':' || format_type(atttypid, atttypmod) || ':'
                                || attnotnull::text ORDER BY attnum)
                             FROM pg_attribute WHERE attrelid=c.oid AND attnum>0 AND NOT attisdropped
                                 AND NOT atthasdef) = ARRAY['worker_id:character varying(160):true',
                                'target_kind:character varying(32):true', 'target_key:character varying(512):true',
                                'path:text:true', 'last_error:text:false']
                        AND (SELECT array_agg(pg_get_constraintdef(oid, true) ORDER BY contype, conname)
                             FROM pg_constraint WHERE conrelid=c.oid AND convalidated) = ARRAY[
                                'CHECK (length(target_key::text) > 0)',
                                'CHECK (target_kind::text = ANY (ARRAY[''RUN''::character varying, ''BENCHMARK_EVIDENCE''::character varying, ''ASSISTANT_CONVERSATION''::character varying, ''CATALOG_MIRROR''::character varying]::text[]))',
                                'FOREIGN KEY (worker_id) REFERENCES run_workers(worker_id)',
                                'PRIMARY KEY (worker_id, target_kind, target_key)']
                        AND (SELECT count(*) FROM pg_constraint WHERE conrelid=c.oid) = 4
                        AND (SELECT count(*) FROM pg_attribute WHERE attrelid=c.oid AND attnum>0 AND NOT attisdropped) = 5
                    FROM pg_class c WHERE c.oid=to_regclass('workspace_cleanup_jobs')
                    """);
        }

        private boolean schemaEffectExists(String query) throws DatabaseException {
            var connection = ((JdbcConnection) getConnection()).getUnderlyingConnection();
            try (var statement = connection.createStatement(); var result = statement.executeQuery(query)) {
                return result.next() && result.getBoolean(1);
            } catch (SQLException failure) {
                throw new DatabaseException("Could not verify an existing worker schema change", failure);
            }
        }

        @Override
        public void commit() throws DatabaseException {
            if (!awaitingReceipt) {
                super.commit();
            }
        }

        @Override
        public void rollback() throws DatabaseException {
            awaitingReceipt = false;
            super.rollback();
        }

        @Override
        public void markChangeSetExecStatus(ChangeSet set, ChangeSet.ExecType execType) throws DatabaseException {
            boolean atomic = awaitingReceipt;
            awaitingReceipt = false;
            try {
                super.markChangeSetExecStatus(set, execType);
            } catch (DatabaseException failure) {
                if (atomic) {
                    try {
                        rollback();
                    } catch (DatabaseException rollbackFailure) {
                        failure.addSuppressed(rollbackFailure);
                    }
                }
                throw failure;
            }
        }
    }

    static SpringLiquibase runtimeLiquibase(DataSource dataSource, LiquibaseProperties properties) {
        var liquibase = new AtomicSchemaLiquibase() {
            @Override
            public void afterPropertiesSet() throws LiquibaseException {
                super.afterPropertiesSet();
                if (!WorkerSchemaMarkers.schemaComplete(getDataSource())) {
                    throw new IllegalStateException("Worker execution v2 requires completed cutover and schema migrations");
                }
            }
        };
        liquibase.setShouldRun(properties.isEnabled());
        configure(liquibase, dataSource, properties, RUNTIME_CHANGELOG, SCHEMA);
        return liquibase;
    }

    static boolean requested(ApplicationArguments arguments) {
        var mode = arguments.getOptionValues(MODE);
        if (List.of("true").equals(mode)) {
            return true;
        }
        if (mode != null && !List.of("false").equals(mode)) {
            throw new IllegalArgumentException("--" + MODE + " requires true or false");
        }
        if (arguments.containsOption(TARGET)) {
            throw new IllegalArgumentException("--" + TARGET + " requires --" + MODE + "=true");
        }
        return false;
    }

    static void run(ApplicationArguments arguments) {
        var targets = arguments.getOptionValues(TARGET);
        if (!List.of(CUTOVER).equals(targets) && !List.of(SCHEMA).equals(targets)) {
            throw new IllegalArgumentException("--" + TARGET + " requires " + CUTOVER + " or " + SCHEMA);
        }
        String target = targets.getFirst();
        try (var context = new SpringApplicationBuilder(WorkerSchemaMigration.class)
                .web(WebApplicationType.NONE).registerShutdownHook(false).run(arguments.getSourceArgs())) {
            var dataSource = context.getBean(DataSource.class);
            if (SCHEMA.equals(target) && !WorkerSchemaMarkers.cutoverComplete(dataSource)) {
                throw new IllegalStateException("worker-v2-cutover must complete before worker-v2-schema");
            }
            var properties = context.getBean(LiquibaseProperties.class);
            var liquibase = SCHEMA.equals(target) ? new AtomicSchemaLiquibase() : new SpringLiquibase();
            liquibase.setResourceLoader(context);
            configure(liquibase, dataSource, properties,
                    CUTOVER.equals(target) ? CUTOVER_CHANGELOG : SCHEMA_CHANGELOG, target);
            liquibase.afterPropertiesSet();
            boolean complete = CUTOVER.equals(target) ? WorkerSchemaMarkers.cutoverComplete(dataSource)
                    : WorkerSchemaMarkers.schemaComplete(dataSource);
            if (!complete) {
                throw new IllegalStateException("Schema migration marker missing after " + target);
            }
        } catch (LiquibaseException ex) {
            throw new IllegalStateException("Schema migration failed for " + target, ex);
        }
    }

    private static void configure(SpringLiquibase liquibase, DataSource dataSource, LiquibaseProperties properties,
            String changelog, String context) {
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog("classpath:db/changelog/" + changelog);
        liquibase.setContexts(context);
        liquibase.setDefaultSchema(properties.getDefaultSchema());
        liquibase.setLiquibaseSchema(properties.getLiquibaseSchema());
        liquibase.setLiquibaseTablespace(properties.getLiquibaseTablespace());
        liquibase.setDatabaseChangeLogTable(properties.getDatabaseChangeLogTable());
        liquibase.setDatabaseChangeLogLockTable(properties.getDatabaseChangeLogLockTable());
    }
}
