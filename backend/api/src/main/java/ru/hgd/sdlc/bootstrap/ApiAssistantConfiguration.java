package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationClient;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantStreamController;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({AssistantStreamController.class, WorkerAssistantConversationClient.class})
public class ApiAssistantConfiguration {
}
