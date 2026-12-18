package ru.hgd.sdlc.bootstrap;

import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.sql.init.dependency.DatabaseInitializationDependencyConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.util.Locale;

@Configuration(proxyBeanMethods = false)
@Import(DatabaseInitializationDependencyConfigurer.class)
class WorkerSchemaRuntimeConfiguration {
    @Bean
    static BeanFactoryPostProcessor workerSchemaOptions(Environment environment) {
        return factory -> {
            String contexts = environment.getProperty("spring.liquibase.contexts", "").toLowerCase(Locale.ROOT);
            if (environment.containsProperty("hgsdlc.schema-migrate-only")
                    || environment.containsProperty("hgsdlc.schema-target")
                    || contexts.contains("worker-v2-cutover")) {
                throw new IllegalStateException("Use the normal application startup to migrate the cluster schema");
            }
            if (environment.getProperty("spring.liquibase.drop-first", Boolean.class, false)) {
                throw new IllegalStateException("spring.liquibase.drop-first is unsupported for worker execution v2 startup");
            }
        };
    }

    @Bean
    WorkerSchemaAdmission workerSchemaAdmission(DataSource dataSource) {
        return new WorkerSchemaAdmission(dataSource);
    }

    @Bean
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
