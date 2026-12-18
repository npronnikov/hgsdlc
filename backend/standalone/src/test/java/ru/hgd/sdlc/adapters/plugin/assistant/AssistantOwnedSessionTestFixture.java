package ru.hgd.sdlc.adapters.plugin.assistant;

import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationLookup;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;

import java.nio.file.Path;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class AssistantOwnedSessionTestFixture {
    private AssistantOwnedSessionTestFixture() {}

    static WorkerRegistrationSession worker(Path workspace) {
        var worker = mock(WorkerRegistrationSession.class);
        when(worker.acceptsWork()).thenReturn(true);
        when(worker.workspaceRoot()).thenReturn(workspace.toString());
        return worker;
    }

    static AssistantConversationLookup conversations() {
        var conversations = mock(AssistantConversationLookup.class);
        when(conversations.findById(any())).thenAnswer(call -> Optional.of(
                AssistantConversationEntity.builder().id(call.getArgument(0)).build()));
        return conversations;
    }
}
