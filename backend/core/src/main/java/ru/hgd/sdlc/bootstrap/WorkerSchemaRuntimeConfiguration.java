package ru.hgd.sdlc.bootstrap;

import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.sql.init.dependency.DatabaseInitializationDependencyConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

import javax.sql.DataSource;
import java.util.Locale;

@Configuration(proxyBeanMethods = false)
@Import(DatabaseInitializationDependencyConfigurer.class)
class WorkerSchemaRuntimeConfiguration {
    @Bean
    static BeanFactoryPostProcessor workerSchemaOptions(Environment environment) {
        return factory -> {
            String changeLog = environment.getProperty("spring.liquibase.change-log", "");
            String contexts = environment.getProperty("spring.liquibase.contexts", "").toLowerCase(Locale.ROOT);
            if (environment.containsProperty("hgsdlc.schema-migrate-only")
                    || environment.containsProperty("hgsdlc.schema-target")
                    || changeLog.endsWith("db.changelog-worker-execution-v2-cutover.yaml")
                    || changeLog.endsWith("db.changelog-worker-execution-v2.yaml")
                    || contexts.contains("worker-v2-cutover")) {
                throw new IllegalStateException("Use standalone Liquibase for Worker execution v2 maintenance");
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

    @Bean
    @Conditional(WorkerExecutionMode.V2Schema.class)
    WorkerSchemaAdmission workerSchemaAdmission(DataSource dataSource) {
        return new WorkerSchemaAdmission(dataSource);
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
}
