package ru.hgd.sdlc.application.assistant.service;

import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

// Strategy per screen family; impls MUST authorize-before-fetch and swallow fetch failures (empty list, never abort).
public interface PageContextResolver {

    /** True if this resolver owns {@code screen}. */
    boolean supports(AssistantScreen screen);

    /** Resolve blocks; called only when {@link #supports} is true. */
    List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user);
}
