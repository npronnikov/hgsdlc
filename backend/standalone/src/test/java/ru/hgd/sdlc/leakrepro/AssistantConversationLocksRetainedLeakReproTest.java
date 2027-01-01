package ru.hgd.sdlc.leakrepro;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationCleanup;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantPageAccess;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Creation is serialized in the database, so no keyed monitor may accumulate in the service. */
class AssistantConversationLocksRetainedLeakReproTest {
    @Test
    void manyOwnersUseDatabaseLocksAndLeaveNoInMemoryMap() {
        var conversations = mock(AssistantConversationRepository.class);
        var owners = mock(AssistantConversationOwnerStore.class);
        when(conversations.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var service = new AssistantChatService(conversations, mock(AssistantChatMessageRepository.class), null,
                mock(AssistantPageAccess.class), () -> 30, null, owners, mock(AssistantConversationCleanup.class));
        for (int i = 0; i < 1000; i++) {
            UUID owner = UUID.randomUUID();
            AssistantConversationEntity chat = service.createConversation(owner, "screen:OVERVIEW");
            assertEquals(owner, chat.getOwnerUserId());
            var order = inOrder(owners, conversations);
            order.verify(owners).lockUser(owner);
            order.verify(conversations).findFirstPageByOwnerUserId(owner, ConversationKind.ASSISTANT, "screen:OVERVIEW", 1);
            order.verify(conversations).save(chat);
            clearInvocations(owners, conversations);
        }
        assertFalse(Arrays.stream(AssistantChatService.class.getDeclaredFields())
                .anyMatch(field -> Map.class.isAssignableFrom(field.getType())));
    }
}
