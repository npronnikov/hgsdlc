package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;

@Configuration(proxyBeanMethods = false)
@Import({WorkerRunAccess.class, WorkerGateConversationController.class})
public class WorkerGateConversationConfiguration {
}
