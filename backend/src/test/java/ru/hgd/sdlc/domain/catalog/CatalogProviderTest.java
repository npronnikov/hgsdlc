package ru.hgd.sdlc.domain.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;

class CatalogProviderTest {

    @Test
    void parsesOpenCodeSkillProvider() {
        Assertions.assertEquals(SkillProvider.from("opencode"), SkillProvider.from("opencode"));
    }

    @Test
    void parsesOpenCodeSubagentProvider() {
        Assertions.assertEquals(SubagentProvider.from("opencode"), SubagentProvider.from("opencode"));
    }
    @Test
    void acceptsNewProviderWithoutAnEnumEntry() {
        Assertions.assertEquals("CUSTOM_ACP", SkillProvider.from("custom-acp").name());
        Assertions.assertEquals("CUSTOM_ACP", SubagentProvider.from("custom-acp").name());
    }
}
