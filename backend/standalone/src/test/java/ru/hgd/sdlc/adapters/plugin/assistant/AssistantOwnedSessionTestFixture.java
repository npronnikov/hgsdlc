package ru.hgd.sdlc.adapters.plugin.assistant;

import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationLookup;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;

import java.nio.file.Path;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class AssistantOwnedSessionTestFixture {
    private AssistantOwnedSessionTestFixture() {}

    static AssistantAcpSessionStore owned(AssistantAcpSessionStore store, Path workspace) {
        var worker = mock(WorkerRegistrationSession.class);
        when(worker.acceptsWork()).thenReturn(true);
        when(worker.workspaceRoot()).thenReturn(workspace.toString());
        var conversations = mock(AssistantConversationLookup.class);
        when(conversations.findById(any())).thenAnswer(call -> Optional.of(
                AssistantConversationEntity.builder().id(call.getArgument(0)).build()));
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("registration", worker);
        beans.registerSingleton("activities", new RunActivityRegistry());
        ReflectionTestUtils.setField(store, "ownedWorkspace", true);
        ReflectionTestUtils.setField(store, "worker", beans.getBeanProvider(WorkerRegistrationSession.class));
        ReflectionTestUtils.setField(store, "activities", beans.getBeanProvider(RunActivityRegistry.class));
        ReflectionTestUtils.setField(store, "conversations", conversations);
        return store;
    }
}
