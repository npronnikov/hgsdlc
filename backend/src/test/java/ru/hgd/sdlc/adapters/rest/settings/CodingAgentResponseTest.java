package ru.hgd.sdlc.adapters.rest.settings;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillResponse;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillSummaryResponse;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillTemplateResponse;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentResponse;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentSummaryResponse;
import ru.hgd.sdlc.adapters.rest.project.ProjectRulesTemplateResponse;
import ru.hgd.sdlc.application.catalog.skill.SkillTemplateService;
import ru.hgd.sdlc.application.project.ProjectRulesTemplateService;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CodingAgentResponseTest {
    @Test
    void responsesUseTheSameCanonicalIdAsTheYamlCatalog() {
        SkillProvider skillProvider = SkillProvider.from("custom-acp");
        SubagentProvider subagentProvider = SubagentProvider.from("custom-acp");
        SkillVersion skill = SkillVersion.builder().codingAgent(skillProvider).status(SkillStatus.DRAFT).build();
        SubagentVersion subagent = SubagentVersion.builder().codingAgent(subagentProvider)
                .status(SubagentStatus.DRAFT).build();

        assertEquals("custom_acp", SkillResponse.from(skill).codingAgent());
        assertEquals("custom_acp", SkillSummaryResponse.from(skill).codingAgent());
        assertEquals("custom_acp", SubagentResponse.from(subagent).codingAgent());
        assertEquals("custom_acp", SubagentSummaryResponse.from(subagent).codingAgent());
        assertEquals("custom_acp", SkillTemplateResponse.from(new SkillTemplateService.SkillTemplate(
                skillProvider, "template", List.of())).provider());
        assertEquals("custom_acp", ProjectRulesTemplateResponse.from(
                new ProjectRulesTemplateService.ProjectRulesTemplate(skillProvider, "CUSTOM.md", "rules")).provider());
    }
}
