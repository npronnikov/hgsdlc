package ru.hgd.sdlc.bootstrap.assistant;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantContextService;
import ru.hgd.sdlc.application.assistant.service.AssistantConversationOwnership;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;

@Configuration(proxyBeanMethods = false)
@Import({AssistantChatService.class, AssistantConversationOwnership.class,
        AssistantProposalService.class, AssistantContextService.class})
public class AssistantOwnedConversationConfiguration {
}
