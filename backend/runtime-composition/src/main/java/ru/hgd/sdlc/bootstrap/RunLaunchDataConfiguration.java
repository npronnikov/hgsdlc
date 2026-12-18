package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import({CatalogFlowParsingConfiguration.class, OrchestrationRunLaunchConfiguration.class,
        IntegrationRunLaunchConfiguration.class})
class RunLaunchDataConfiguration {
}
