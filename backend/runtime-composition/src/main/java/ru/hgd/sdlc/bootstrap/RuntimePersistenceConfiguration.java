package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import ru.hgd.sdlc.bootstrap.identity.IdentityPersistenceConfiguration;
import ru.hgd.sdlc.bootstrap.projects.ProjectPersistenceConfiguration;

@Configuration(proxyBeanMethods = false)
@EntityScan(basePackages = {"ru.hgd.sdlc.domain", "ru.hgd.sdlc.adapters.persistence.auth",
        "ru.hgd.sdlc.adapters.persistence.team", "ru.hgd.sdlc.adapters.persistence.project",
        "ru.hgd.sdlc.adapters.persistence.settings", "ru.hgd.sdlc.adapters.persistence.externalgate", "ru.hgd.sdlc.adapters.persistence.catalog",
        "ru.hgd.sdlc.adapters.persistence.publication", "ru.hgd.sdlc.adapters.persistence.assistant"})
@EnableJpaRepositories(basePackages = "ru.hgd.sdlc.adapters.persistence")
@Import({ConfigurationPersistence.class, OrchestrationPersistenceConfiguration.class, IdentityPersistenceConfiguration.class, ProjectPersistenceConfiguration.class, CatalogRuntimePersistenceConfiguration.class, ScmPersistenceConfiguration.class, AssistantPersistenceConfiguration.class, WorkerSchemaRuntimeConfiguration.class,
        RunEventPublicationConfiguration.class})
public class RuntimePersistenceConfiguration {
}
