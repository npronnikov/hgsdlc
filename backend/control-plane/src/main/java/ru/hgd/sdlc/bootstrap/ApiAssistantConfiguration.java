package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantController;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantContextController;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantProposalController;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantStreamController;
import ru.hgd.sdlc.application.assistant.service.AssistantModelCatalog;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({AssistantConversationConfiguration.class, AssistantController.class, AssistantProposalController.class,
        AssistantStreamController.class, AssistantContextController.class, AssistantModelCatalog.class})
public class ApiAssistantConfiguration {
}
