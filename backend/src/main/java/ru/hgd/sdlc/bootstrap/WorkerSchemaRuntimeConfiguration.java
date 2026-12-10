package ru.hgd.sdlc.bootstrap;

import liquibase.integration.spring.SpringLiquibase;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseProperties;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.serverstate.WorkerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRuntimeSchedule;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import javax.sql.DataSource;
import java.util.Locale;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LiquibaseProperties.class)
class WorkerSchemaRuntimeConfiguration {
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
            if (WorkerExecutionMode.from(environment).schemaV2()
                    && environment.getProperty("spring.liquibase.drop-first", Boolean.class, false)) {
                throw new IllegalStateException("spring.liquibase.drop-first is unsupported for worker execution v2 startup");
            }
        };
    }

    @Bean
    @Conditional(WorkerExecutionMode.PreviousSchema.class)
    static BeanPostProcessor legacyDatabaseAdmission() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof DataSource dataSource && WorkerSchemaMarkers.migrationStarted(dataSource)) {
                    throw new IllegalStateException("Worker execution v2 migration has started. Complete both migration "
                            + "targets before starting the application");
                }
                return bean;
            }
        };
    }

    // Keep Spring Boot's database initialization ordering with the v2 changelog and transaction handling.
    @Bean
    @Conditional(WorkerExecutionMode.V2Schema.class)
    SpringLiquibase workerSchemaLiquibase(DataSource dataSource, LiquibaseProperties properties) {
        return WorkerSchemaMigration.runtimeLiquibase(dataSource, properties);
    }

    @Bean
    @Conditional(WorkerExecutionMode.V2Schema.class)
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
    @Conditional(WorkerExecutionMode.V2Schema.class)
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
