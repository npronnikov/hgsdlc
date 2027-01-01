package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.application.assistant.model.AssistantContextTurn;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.UUID;

public interface AssistantContexts {
    record Preview(String prompt) {}
    record History(List<AssistantContextTurn> items) {}

    History history(UUID conversationId, User user);
    Preview preview(ChatContext context, User user);
}
