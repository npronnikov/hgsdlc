package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

public interface AssistantPromptConstruction {
    Result buildWithCounts(List<AssistantChatMessageEntity> history, ChatContext context, User user, ContextDedup dedup);

    interface Result {
        String prompt();
        int inlinedBlocks();
        int dedupedBlocks();
    }
}
