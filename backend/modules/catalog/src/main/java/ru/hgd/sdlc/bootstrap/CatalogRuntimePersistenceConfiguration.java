package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.catalog.workflow.WorkflowJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.workflow.WorkflowRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.CatalogOperationLeaseStoreImpl;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.settings.CatalogOperations;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;

@Configuration(proxyBeanMethods = false)
public class CatalogRuntimePersistenceConfiguration {
    @Bean
    CatalogOperationLeaseStore catalogOperationLeaseStore(JdbcTemplate jdbc) {
        return new CatalogOperationLeaseStoreImpl(jdbc);
    }

    @Bean
    CatalogOperations catalogOperations(CatalogOperationLeaseStore store) {
        return new CatalogOperations(store);
    }

    @Bean
    WorkflowRepository workflowRepository(WorkflowJpaRepository repository) {
        return new WorkflowRepositoryImpl(repository);
    }
}
