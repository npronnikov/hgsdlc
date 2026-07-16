package ru.hgd.sdlc.adapters.plugin.agent;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class ClaudeCodingAgentStrategyTest {

    @Test
    void codingAgentIdIsClaude() {
        ClaudeCodingAgentStrategy strategy = new ClaudeCodingAgentStrategy(
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );

        Assertions.assertEquals("claude", strategy.codingAgent());
    }
}
