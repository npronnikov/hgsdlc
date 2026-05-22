package ru.hgd.sdlc.application.assistant.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

// Dispatcher for non-run screens (RUN/PROJECT path is in AssistantPromptBuilder); a resolver failure logs+empties and never aborts the prompt.
@Slf4j
@Service
public class AssistantPageContextService {

    /** A single page_data block the builder will fence + cap + dedup. */
    public record ContextBlock(String source, String id, String body) {}

    private final List<PageContextResolver> resolvers;

    public AssistantPageContextService(List<PageContextResolver> resolvers) {
        // Wiring-time invariant: each screen owned by <=1 resolver; first-match-wins dispatch would otherwise let overlap shadow in registration order. Fails fast. (#12)
        for (AssistantScreen screen : AssistantScreen.values()) {
            PageContextResolver first = null;
            for (PageContextResolver resolver : resolvers) {
                if (resolver.supports(screen)) {
                    if (first != null) {
                        throw new IllegalStateException(
                                "Assistant screen " + screen + " is claimed by multiple PageContextResolver beans ("
                                        + first.getClass().getSimpleName() + " and " + resolver.getClass().getSimpleName()
                                        + ") — supports() sets must be pairwise disjoint");
                    }
                    first = resolver;
                }
            }
        }
        this.resolvers = resolvers;
    }

    // Returns empty for run-centric/unknown screens (builder's job, or no list content).
    public List<ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        if (screen == null || context == null || user == null || screen == AssistantScreen.UNKNOWN) {
            return List.of();
        }
        try {
            for (PageContextResolver resolver : resolvers) {
                if (resolver.supports(screen)) {
                    return resolver.resolve(screen, context, user);
                }
            }
            return List.of();
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: resolve failed for screen {}: {}", screen, ex.toString());
            return List.of();
        }
    }
}
