package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowValidationController;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.bootstrap.AgentCatalogPersistenceConfiguration;

@Configuration(proxyBeanMethods = false)
@Import({AgentCatalogPersistenceConfiguration.class, FlowValidationController.class, FlowValidationService.class,
        FlowValidator.class})
public class ApiFlowAuthoringConfiguration {
}
