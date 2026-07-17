package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class AgentRulesFileTest {

    @Test
    void opencodeUsesAgentsMdRulesFile() {
        Assertions.assertEquals("AGENTS.md", AgentRulesFile.forAgent("opencode"));
    }
}
