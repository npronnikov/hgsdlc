package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationClient;

@Configuration(proxyBeanMethods = false)
@Import(WorkerGateConversationClient.class)
public class ApiGateConversationConfiguration {
}
