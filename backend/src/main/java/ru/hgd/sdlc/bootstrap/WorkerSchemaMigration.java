package ru.hgd.sdlc.bootstrap;

import liquibase.exception.LiquibaseException;
import liquibase.integration.spring.SpringLiquibase;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseProperties;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import javax.sql.DataSource;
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
            var liquibase = new SpringLiquibase();
            liquibase.setResourceLoader(context);
            liquibase.setDataSource(dataSource);
            liquibase.setChangeLog("classpath:db/changelog/" + (CUTOVER.equals(target) ? CUTOVER_CHANGELOG : SCHEMA_CHANGELOG));
            liquibase.setContexts(target);
            liquibase.setDefaultSchema(properties.getDefaultSchema());
            liquibase.setLiquibaseSchema(properties.getLiquibaseSchema());
            liquibase.setLiquibaseTablespace(properties.getLiquibaseTablespace());
            liquibase.setDatabaseChangeLogTable(properties.getDatabaseChangeLogTable());
            liquibase.setDatabaseChangeLogLockTable(properties.getDatabaseChangeLogLockTable());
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
}
