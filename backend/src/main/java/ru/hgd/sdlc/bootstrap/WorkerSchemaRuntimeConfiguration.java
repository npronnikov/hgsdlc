package ru.hgd.sdlc.bootstrap;

import liquibase.integration.spring.SpringLiquibase;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.serverstate.WorkerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRuntimeSchedule;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import javax.sql.DataSource;
import java.util.Locale;

@Configuration(proxyBeanMethods = false)
class WorkerSchemaRuntimeConfiguration {
    static final String SCHEMA_ENABLED = "hgsdlc.worker.schema-v2.enabled";

    @Bean
    static BeanFactoryPostProcessor workerSchemaOptions(Environment environment) {
        return factory -> {
            String changeLog = environment.getProperty("spring.liquibase.change-log", "");
            String contexts = environment.getProperty("spring.liquibase.contexts", "").toLowerCase(Locale.ROOT);
            if (changeLog.endsWith(WorkerSchemaMigration.CUTOVER_CHANGELOG)
                    || changeLog.endsWith(WorkerSchemaMigration.SCHEMA_CHANGELOG)
                    || contexts.contains(WorkerSchemaMigration.CUTOVER)
                    || contexts.contains(WorkerSchemaMigration.SCHEMA)) {
                throw new IllegalStateException("Use --hgsdlc.schema-migrate-only=true for worker execution v2 migrations");
            }
            if (environment.getProperty(SCHEMA_ENABLED, Boolean.class, false)
                    && !environment.getProperty("hgsdlc.worker.enabled", Boolean.class, false)) {
                throw new IllegalStateException(SCHEMA_ENABLED + " requires hgsdlc.worker.enabled=true");
            }
        };
    }

    @Bean
    @ConditionalOnProperty(name = SCHEMA_ENABLED, havingValue = "false", matchIfMissing = true)
    static BeanPostProcessor legacyDatabaseAdmission() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof DataSource dataSource && WorkerSchemaMarkers.migrationStarted(dataSource)) {
                    throw new IllegalStateException("Worker execution v2 migration has started. Complete both migration "
                            + "targets and set " + SCHEMA_ENABLED + "=true before starting the application");
                }
                return bean;
            }
        };
    }

    // Replaces automatic Liquibase and retains Spring Boot's database initialization ordering.
    @Bean
    @ConditionalOnProperty(name = SCHEMA_ENABLED, havingValue = "true")
    SpringLiquibase workerSchemaVerification(DataSource dataSource) {
        var verifier = new SpringLiquibase() {
            @Override
            public void afterPropertiesSet() {
                if (!WorkerSchemaMarkers.schemaComplete(getDataSource())) {
                    throw new IllegalStateException("Worker execution v2 requires completed cutover and schema migrations");
                }
            }
        };
        verifier.setDataSource(dataSource);
        return verifier;
    }

    @Bean
    @ConditionalOnProperty(name = SCHEMA_ENABLED, havingValue = "true")
    HibernatePropertiesCustomizer workerMetricsTableName() {
        var names = new CamelCaseToUnderscoresNamingStrategy() {
            @Override
            public Identifier toPhysicalTableName(Identifier name, JdbcEnvironment environment) {
                if (name != null && "server_metric_samples".equals(name.getText())) {
                    return Identifier.toIdentifier("worker_metric_samples", name.isQuoted());
                }
                return super.toPhysicalTableName(name, environment);
            }
        };
        return properties -> properties.put("hibernate.physical_naming_strategy", names);
    }

    @Bean
    @ConditionalOnProperty(name = SCHEMA_ENABLED, havingValue = "true")
    ServerMetricSampleRepository workerMetricSampleRepository(JdbcTemplate jdbc,
            ObjectProvider<WorkerRegistrationSession> workers, SystemSettingStore settings,
            ObjectProvider<WorkerScheduleLeadership> leaders) {
        return new WorkerMetricSampleRepositoryImpl(jdbc, () -> {
            var worker = workers.getIfAvailable();
            return worker == null ? null : worker.identity();
        }, () -> WorkerRuntimeSchedule.heartbeatStaleAfter(settings), () -> {
            var leader = leaders.getIfAvailable();
            return leader != null && leader.lockCurrentLeader();
        });
    }
}
