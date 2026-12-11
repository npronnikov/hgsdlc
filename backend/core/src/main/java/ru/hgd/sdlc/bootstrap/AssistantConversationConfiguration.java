package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.assistant.service.AssistantChatProperties;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantConversationOwnership;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;

@Configuration(proxyBeanMethods = false)
@Import({AssistantChatProperties.class, AssistantChatService.class, AssistantConversationOwnership.class,
        AssistantEventBus.class, AssistantProposalService.class})
public class AssistantConversationConfiguration {
}
