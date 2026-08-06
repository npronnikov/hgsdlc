package ru.hgd.sdlc.application.assistant.service;

/**
 * Per-session view over the body-hash set of {@code <page_data>} blocks already
 * injected into one ACP session during its lifetime.
 *
 * <p>Used by {@link AssistantPromptBuilder} to skip re-injecting any block whose
 * capped body-content hash was already sent to that session this session-lifetime
 * (warm session), and to re-inject a block the moment its body actually changes.
 * The view is RESET when the session is cold (fresh / missing / evicted) so every
 * block re-injects on a cold rebuild.
 *
 * <p>This is an {@code application}-layer port; the map-backed implementation
 * lives inside the adapter-layer {@code AssistantAcpSessionStore} so the
 * hexagonal boundary stays intact.
 */
public interface ContextDedup {

    /** Has a block with this body-hash already been recorded this session-lifetime? */
    boolean seen(String hash);

    /** Record a body-hash as having been injected this session-lifetime. */
    void record(String hash);
}
