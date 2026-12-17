package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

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
        when(skills.findBySkillVersionIdOrderByPathAsc(skill.getId())).thenReturn(List.of(
                SkillFileEntity.builder().skillVersionId(skill.getId()).path("SKILL.md").textContent("# Review").build()));
        when(subagents.findFirstByCanonicalName("security@1")).thenReturn(Optional.of(subagent));
        when(content.resolveRuntimeSubagentDefinition(subagent)).thenReturn("# Security");

        BenchmarkJudgeCatalog catalog = new BenchmarkJudgeCatalog(skills, subagents);
        BenchmarkJudgeResources resources = new BenchmarkJudgeResources(skills, catalog, content);
        resources.materialize(root, "qwen", List.of("review@1"), List.of("security@1"));

        assertEquals("# Review", Files.readString(root.resolve(".qwen/skills/review@1/SKILL.md")));
        assertEquals("# Security", Files.readString(root.resolve(".qwen/agents/security.md")));
        assertThrows(ValidationException.class,
                () -> catalog.validate("codex", List.of("review@1"), List.of("security@1")));
    }
    @Test
    void materializesFrozenJudgeResourcesWithoutLiveCatalog() throws Exception {
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        var packages = new SkillPackageService(CatalogTextLength.CODE_POINTS);
        var prepared = packages.prepareForSave(List.of(
                new SkillFilePayload("SKILL.md", "# Review", false),
                new SkillFilePayload("scripts/check.sh", "#!/bin/sh\nexit 0\n", true)));
        var skill = SkillVersion.builder().id(UUID.randomUUID()).canonicalName("review@1")
                .codingAgent(SkillProvider.QWEN).checksum(prepared.packageChecksum()).build();
        var files = prepared.files().stream().map(file -> SkillFileEntity.builder().skillVersionId(skill.getId())
                .path(file.path()).textContent(file.textContent()).role(file.role()).mediaType(file.mediaType())
                .sizeBytes(file.sizeBytes()).executable(file.executable()).build()).toList();
        var subagent = SubagentVersion.builder().canonicalName("security@1").subagentId("security")
                .codingAgent(SubagentProvider.QWEN).definitionContent("# Security")
                .checksum(ChecksumUtil.sha256("# Security")).build();
        var snapshot = new CatalogExecutionSnapshots.Snapshot(null,
                Map.of("review@1", new CatalogExecutionSnapshots.SkillPackage(skill, files)),
                Map.of("security@1", subagent));
        var resolver = new CatalogContentResolver(packages, new JsonPayloads(new ObjectMapper().findAndRegisterModules()));
        var resources = new BenchmarkJudgeResources(skills, new BenchmarkJudgeCatalog(skills, subagents), resolver);

        resources.materialize(root, "qwen", List.of("review@1"), List.of("security@1"), snapshot);

        assertEquals("# Review", Files.readString(root.resolve(".qwen/skills/review@1/SKILL.md")));
        assertEquals("# Security", Files.readString(root.resolve(".qwen/agents/security.md")));
        org.junit.jupiter.api.Assertions.assertTrue(Files.isExecutable(root.resolve(".qwen/skills/review@1/scripts/check.sh")));
        verifyNoInteractions(skills, subagents);
    }
}
