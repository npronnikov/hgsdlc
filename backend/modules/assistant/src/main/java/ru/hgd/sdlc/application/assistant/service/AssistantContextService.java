package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantChats;
import ru.hgd.sdlc.application.assistant.port.in.AssistantContexts;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAgentSessions;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnHistory;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RequiredArgsConstructor
public class AssistantContextService implements AssistantContexts {
    private final AssistantChats chats;
    private final AssistantAgentSessions sessions;
    private final AssistantTurnHistory prompts;

    @Override
    public History history(UUID conversationId, User user) {
        chats.requireReadableConversation(conversationId, user);
        return new History(sessions.context(conversationId));
    }

    @Override
    public Preview preview(ChatContext context, User user) {
        AssistantTurnInput.validateContext(context);
        return new Preview(SecretRedactor.redact(prompts.preview(user, context)));
    }
}
