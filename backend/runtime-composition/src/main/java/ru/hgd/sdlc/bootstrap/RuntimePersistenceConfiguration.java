package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import ru.hgd.sdlc.bootstrap.secret.SecretStoreConfiguration;
import ru.hgd.sdlc.bootstrap.secret.SecretStoreRepositoryImpl;
import ru.hgd.sdlc.bootstrap.identity.IdentityPersistenceConfiguration;
import ru.hgd.sdlc.bootstrap.projects.ProjectPersistenceConfiguration;

/** All roles share the managed model. Settings (including MCP) and external gate packages span owners. */
@Configuration(proxyBeanMethods = false)
@EntityScan(basePackages = {
        "ru.hgd.sdlc.domain.auth",
        "ru.hgd.sdlc.adapters.persistence.auth",
        "ru.hgd.sdlc.adapters.persistence.team",
        "ru.hgd.sdlc.domain.project",
        "ru.hgd.sdlc.adapters.persistence.project",
        "ru.hgd.sdlc.domain.execution",
        "ru.hgd.sdlc.domain.idempotency",
        "ru.hgd.sdlc.domain.externalgate",
        "ru.hgd.sdlc.adapters.persistence.externalgate",
        "ru.hgd.sdlc.bootstrap.secret",
        "ru.hgd.sdlc.adapters.persistence.settings",
        "ru.hgd.sdlc.adapters.persistence.catalog.skill",
        "ru.hgd.sdlc.adapters.persistence.catalog.subagent",
        "ru.hgd.sdlc.adapters.persistence.catalog.workflow",
        "ru.hgd.sdlc.adapters.persistence.publication",
        "ru.hgd.sdlc.adapters.persistence.assistant",
        "ru.hgd.sdlc.domain.assistant", // ProposalKindConverter
        "ru.hgd.sdlc.domain.webhook",
        "ru.hgd.sdlc.domain.serverstate",
        "ru.hgd.sdlc.domain.shared.persistence", // StringListJsonConverter
        "ru.hgd.sdlc.domain.useractivity" // UserActivityEventEntity
})
@EnableJpaRepositories(basePackages = {
        "ru.hgd.sdlc.adapters.persistence.auth",
        "ru.hgd.sdlc.adapters.persistence.team",
        "ru.hgd.sdlc.adapters.persistence.project",
        "ru.hgd.sdlc.adapters.persistence.execution",
        "ru.hgd.sdlc.adapters.persistence.idempotency",
        "ru.hgd.sdlc.adapters.persistence.externalgate",
        "ru.hgd.sdlc.bootstrap.secret",
        "ru.hgd.sdlc.adapters.persistence.settings",
        "ru.hgd.sdlc.adapters.persistence.catalog.skill",
        "ru.hgd.sdlc.adapters.persistence.catalog.subagent",
        "ru.hgd.sdlc.adapters.persistence.catalog.workflow",
        "ru.hgd.sdlc.adapters.persistence.publication",
        "ru.hgd.sdlc.adapters.persistence.assistant",
        "ru.hgd.sdlc.adapters.persistence.webhook",
        "ru.hgd.sdlc.adapters.persistence.useractivity"
})
@Import({ConfigurationPersistence.class, OrchestrationPersistenceConfiguration.class, IdentityPersistenceConfiguration.class, ProjectPersistenceConfiguration.class, CatalogRuntimePersistenceConfiguration.class, ScmPersistenceConfiguration.class, AssistantPersistenceConfiguration.class, WorkerSchemaRuntimeConfiguration.class,
        RunEventPublicationConfiguration.class, SecretStoreConfiguration.class, SecretStoreRepositoryImpl.class})
public class RuntimePersistenceConfiguration {
}
