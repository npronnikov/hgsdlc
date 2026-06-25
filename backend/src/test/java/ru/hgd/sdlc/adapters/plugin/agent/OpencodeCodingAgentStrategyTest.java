package ru.hgd.sdlc.adapters.plugin.agent;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.AgentSessionCommandMode;

class OpencodeCodingAgentStrategyTest {

    private OpencodeCodingAgentStrategy newStrategy() {
        return new OpencodeCodingAgentStrategy(null, null, null, null, null, null, null, null);
    }

    @Test
    void codingAgentKeyIsOpencode() {
        Assertions.assertEquals("opencode", newStrategy().codingAgent());
    }

    @Test
    void newSessionLeavesCommandUnchanged() {
        String command = newStrategy().appendSessionCommand(
                "opencode run 'prompt'",
                AgentSessionCommandMode.NEW_SESSION,
                "sess-123"
        );

        Assertions.assertEquals("opencode run 'prompt'", command);
    }

    @Test
    void resumeWithoutSessionIdContinuesLastSession() {
        String command = newStrategy().appendSessionCommand(
                "opencode run 'prompt'",
                AgentSessionCommandMode.RESUME_PREVIOUS_SESSION,
                "   "
        );

        Assertions.assertEquals("opencode run 'prompt' --continue", command);
    }

    @Test
    void resumeWithSessionIdAppendsSessionFlag() {
        String command = newStrategy().appendSessionCommand(
                "opencode run 'prompt'",
                AgentSessionCommandMode.RESUME_PREVIOUS_SESSION,
                "sess-123"
        );

        Assertions.assertEquals("opencode run 'prompt' --session 'sess-123'", command);
    }
}
