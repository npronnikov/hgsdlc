package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.domain.auth.User;


public interface AssistantPromptConstruction {
    Result buildWithCounts(ChatContext context, User user, ContextDedup dedup);

    interface Result {
        String prompt();
        int inlinedBlocks();
        int dedupedBlocks();
    }
}
