package ru.hgd.sdlc.adapters.plugin.agent;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.AgentSessionCommandMode;

class CodexCodingAgentStrategyTest {

    @Test
    void newSessionLeavesCommandUnchanged() {
        CodexCodingAgentStrategy strategy = new CodexCodingAgentStrategy(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );

        String command = strategy.appendSessionCommand(
                "codex -a never exec --cwd /repo 'prompt'",
                AgentSessionCommandMode.NEW_SESSION,
                null
        );

        Assertions.assertEquals("codex -a never exec --cwd /repo 'prompt'", command);
    }

    @Test
    void resumeWithSessionIdUsesExplicitResumeTarget() {
        CodexCodingAgentStrategy strategy = new CodexCodingAgentStrategy(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );

        String command = strategy.appendSessionCommand(
                "codex -a never exec --cwd /repo 'prompt'",
                AgentSessionCommandMode.RESUME_PREVIOUS_SESSION,
                "thread-123"
        );

        Assertions.assertEquals("codex -a never exec resume 'thread-123' --cwd /repo 'prompt'", command);
    }

    @Test
    void resumeWithoutSessionIdFallsBackToLastSession() {
        CodexCodingAgentStrategy strategy = new CodexCodingAgentStrategy(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );

        String command = strategy.appendSessionCommand(
                "codex -a never exec --cwd /repo 'prompt'",
                AgentSessionCommandMode.RESUME_PREVIOUS_SESSION,
                "   "
        );

        Assertions.assertEquals("codex -a never exec resume --last --cwd /repo 'prompt'", command);
    }
}
