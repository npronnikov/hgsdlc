package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantCleanupQueueBridge;
import ru.hgd.sdlc.adapters.persistence.assistant.GateChatStoreImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkspaceCleanupQueueImpl;

/** Composition facade retaining the existing role and fixture imports. */
@Configuration(proxyBeanMethods = false)
@Import({ru.hgd.sdlc.bootstrap.assistant.AssistantOwnedPersistenceConfiguration.class,
        WorkspaceCleanupQueueImpl.class, GateChatStoreImpl.class, AssistantCleanupQueueBridge.class})
public class AssistantPersistenceConfiguration {}
