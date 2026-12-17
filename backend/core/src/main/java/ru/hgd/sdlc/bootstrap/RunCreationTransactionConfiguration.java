package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunCreationTxService;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.execution.service.RunCreationGuard;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameterService;

@Configuration(proxyBeanMethods = false)
@Import({ExternalGateCallbackConfiguration.class, RunCreationTxService.class, RunCreationGuard.class, CatalogExecutionSnapshots.class,
        AgentCatalogPersistenceConfiguration.class, SkillPackageService.class,
        AuditTxService.class, ExternalGateBindingService.class, ExternalGateRequestParameterService.class,
        StepContextResolver.class, JenkinsExternalGateProvider.class})
public class RunCreationTransactionConfiguration {
}
