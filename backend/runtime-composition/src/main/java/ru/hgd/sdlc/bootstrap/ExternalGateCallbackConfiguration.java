package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import({IntegrationExternalGateConfiguration.class, OrchestrationExternalGateConfiguration.class})
public class ExternalGateCallbackConfiguration {
}
