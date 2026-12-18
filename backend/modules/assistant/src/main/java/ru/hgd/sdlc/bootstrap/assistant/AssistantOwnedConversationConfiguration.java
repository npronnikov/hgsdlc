package ru.hgd.sdlc.bootstrap.assistant;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.assistant.service.AssistantChatProperties;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantConversationOwnership;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;

@Configuration(proxyBeanMethods = false)
@Import({AssistantChatProperties.class, AssistantChatService.class, AssistantConversationOwnership.class,
        AssistantProposalService.class})
public class AssistantOwnedConversationConfiguration {
}
