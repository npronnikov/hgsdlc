package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenchmarkJudgeResourcesTest {
    @TempDir Path root;

    @Test
    void selectedCatalogResourcesAreAvailableInJudgeWorkspace() throws Exception {
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        CatalogContentResolver content = mock(CatalogContentResolver.class);
        SkillVersion skill = SkillVersion.builder().id(UUID.randomUUID()).canonicalName("review@1")
                .codingAgent(SkillProvider.QWEN).status(SkillStatus.PUBLISHED).build();
        SubagentVersion subagent = SubagentVersion.builder().id(UUID.randomUUID())
                .canonicalName("security@1").subagentId("security")
                .codingAgent(SubagentProvider.QWEN).status(SubagentStatus.PUBLISHED).build();
        when(skills.findFirstByCanonicalName("review@1")).thenReturn(Optional.of(skill));
        when(skills.findBySkillVersionIdOrderByPathAsc(skill.getId())).thenReturn(List.of());
        when(subagents.findFirstByCanonicalName("security@1")).thenReturn(Optional.of(subagent));
        when(content.resolveSkillMarkdown(skill)).thenReturn("# Review");
        when(content.resolveSubagentDefinition(subagent)).thenReturn("# Security");

        BenchmarkJudgeCatalog catalog = new BenchmarkJudgeCatalog(skills, subagents);
        BenchmarkJudgeResources resources = new BenchmarkJudgeResources(skills, catalog, content);
        resources.materialize(root, "qwen", List.of("review@1"), List.of("security@1"));

        assertEquals("# Review", Files.readString(root.resolve(".qwen/skills/review@1/SKILL.md")));
        assertEquals("# Security", Files.readString(root.resolve(".qwen/agents/security.md")));
        assertThrows(ValidationException.class,
                () -> catalog.validate("codex", List.of("review@1"), List.of("security@1")));
    }
}
