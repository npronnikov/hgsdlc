package ru.hgd.sdlc.adapters.plugin.agent;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class OpenCodeCodingAgentStrategyTest {

    @Test
    void opencodeUsesAgentsMdRulesFile() {
        OpenCodeCodingAgentStrategy strategy = new OpenCodeCodingAgentStrategy(
                null,
                null,
                null,
                null,
                null,
                null
        );

        Assertions.assertEquals("AGENTS.md", strategy.rulesFileName());
    }

    @Test
    void codingAgentIdIsOpencode() {
        OpenCodeCodingAgentStrategy strategy = new OpenCodeCodingAgentStrategy(
                null,
                null,
                null,
                null,
                null,
                null
        );

        Assertions.assertEquals("opencode", strategy.codingAgent());
    }
}
