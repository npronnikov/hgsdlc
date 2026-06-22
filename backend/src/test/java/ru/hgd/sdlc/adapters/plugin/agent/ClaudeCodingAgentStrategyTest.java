package ru.hgd.sdlc.adapters.plugin.agent;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.AgentSessionCommandMode;

class ClaudeCodingAgentStrategyTest {

    @Test
    void newSessionUsesClaudeSessionIdFlag() {
        ClaudeCodingAgentStrategy strategy = new ClaudeCodingAgentStrategy(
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
                "claude --dangerously-skip-permissions --output-format stream-json --verbose -p 'prompt'",
                AgentSessionCommandMode.NEW_SESSION,
                "ece9acd7-0f7d-402a-883a-b47689811435"
        );

        Assertions.assertEquals(
                "claude --dangerously-skip-permissions --output-format stream-json --verbose -p 'prompt' --session-id 'ece9acd7-0f7d-402a-883a-b47689811435'",
                command
        );
    }
}
