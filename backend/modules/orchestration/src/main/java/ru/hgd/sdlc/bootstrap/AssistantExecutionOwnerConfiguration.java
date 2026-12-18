package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.AssistantExecutionOwnerAccess;

@Configuration(proxyBeanMethods = false)
@Import(AssistantExecutionOwnerAccess.class)
public class AssistantExecutionOwnerConfiguration {
}
