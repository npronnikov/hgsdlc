package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.sql.init.dependency.AbstractBeansOfTypeDatabaseInitializerDetector;
import org.springframework.core.Ordered;

import javax.sql.DataSource;
import java.util.Set;

record WorkerSchemaAdmission(DataSource dataSource) implements InitializingBean {
    @Override
    public void afterPropertiesSet() {
        if (!WorkerSchemaMarkers.schemaComplete(dataSource)) {
            throw new IllegalStateException("Worker execution v2 requires completed cutover and schema migrations");
        }
    }

    static final class Detector extends AbstractBeansOfTypeDatabaseInitializerDetector {
        @Override
        public int getOrder() {
            // Check schema markers after Liquibase and before any database-dependent beans start.
            return Ordered.LOWEST_PRECEDENCE;
        }

        @Override
        protected Set<Class<?>> getDatabaseInitializerBeanTypes() {
            return Set.of(WorkerSchemaAdmission.class);
        }
    }
}
