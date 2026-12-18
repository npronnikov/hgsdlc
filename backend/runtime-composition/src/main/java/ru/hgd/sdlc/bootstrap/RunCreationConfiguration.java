package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;

@Configuration(proxyBeanMethods = false)
@Import({OrchestrationRunCreationConfiguration.class, RunLaunchDataConfiguration.class,
        ExternalGateCallbackConfiguration.class, AgentCatalogPersistenceConfiguration.class,
        JenkinsExternalGateProvider.class})
public class RunCreationConfiguration {
}
