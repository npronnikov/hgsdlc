package ru.hgd.sdlc.application.publication;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class CatalogYamlWriterTest {

    private static final Instant APPROVED_AT = Instant.parse("2026-09-24T10:15:30Z");

    @TempDir
    Path repoPath;

    private final SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
    private final CatalogYamlWriter writer = new CatalogYamlWriter(skillRepository, new SkillPackageService(),
            ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport.fromApplicationConfig());

    @Test
    void writeSkillFilesCarriesApproverIntoMetadataYaml() throws IOException {
        SkillVersion skill = SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId("skill-a")
                .version("1.0")
                .canonicalName("skill-a@1.0")
                .name("skill-a")
                .description("Test skill")
                .scope("organization")
                .skillMarkdown("# skill-a\n")
                .approvedBy("bob")
                .approvedAt(APPROVED_AT)
                .savedBy("alice")
                .savedAt(Instant.now())
                .build();
        Mockito.when(skillRepository.findBySkillVersionIdOrderByPathAsc(skill.getId())).thenReturn(List.of());

        writer.writeSkillFiles(repoPath, "skills/skill-a/1.0", skill, "main");

        String metadata = Files.readString(repoPath.resolve("skills/skill-a/1.0/metadata.yaml"), StandardCharsets.UTF_8);
        Assertions.assertTrue(metadata.contains("approved_by: \"bob\""),
                "artifact of record must name the approver, got:\n" + metadata);
        Assertions.assertTrue(metadata.contains("approved_at: \"" + APPROVED_AT + "\""),
                "artifact of record must carry the real approval time, got:\n" + metadata);
    }

    @Test
    void writeSkillFilesRendersEmptyApprovalForUnstampedEntity() throws IOException {
        SkillVersion skill = SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId("skill-draft")
                .version("1.0")
                .canonicalName("skill-draft@1.0")
                .name("skill-draft")
                .description("Draft skill")
                .scope("organization")
                .skillMarkdown("# skill-draft\n")
                .savedBy("alice")
                .savedAt(Instant.now())
                .build();
        Mockito.when(skillRepository.findBySkillVersionIdOrderByPathAsc(skill.getId())).thenReturn(List.of());

        writer.writeSkillFiles(repoPath, "skills/skill-draft/1.0", skill, "main");

        String metadata = Files.readString(repoPath.resolve("skills/skill-draft/1.0/metadata.yaml"), StandardCharsets.UTF_8);
        Assertions.assertTrue(metadata.contains("approved_by: ''"));
        Assertions.assertTrue(metadata.contains("approved_at: ''"));
    }

    @Test
    void writeSubagentFilesCarriesApproverIntoMetadataYaml() throws IOException {
        SubagentVersion subagent = SubagentVersion.builder()
                .id(UUID.randomUUID())
                .subagentId("subagent-a")
                .version("1.0")
                .canonicalName("subagent-a@1.0")
                .name("subagent-a")
                .description("Test subagent")
                .scope("organization")
                .definitionContent("# subagent-a\n")
                .approvedBy("carol")
                .approvedAt(APPROVED_AT)
                .savedBy("alice")
                .savedAt(Instant.now())
                .build();

        writer.writeSubagentFiles(repoPath, "subagents/subagent-a/1.0", subagent, "main");

        String metadata = Files.readString(repoPath.resolve("subagents/subagent-a/1.0/metadata.yaml"), StandardCharsets.UTF_8);
        Assertions.assertTrue(metadata.contains("approved_by: \"carol\""),
                "artifact of record must name the approver, got:\n" + metadata);
        Assertions.assertTrue(metadata.contains("approved_at: \"" + APPROVED_AT + "\""),
                "artifact of record must carry the real approval time, got:\n" + metadata);
    }

    @Test
    void writeFlowFilesCarriesApproverIntoMetadataYaml() throws IOException {
        FlowVersion flow = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("flow-a")
                .version("1.0")
                .canonicalName("flow-a@1.0")
                .title("flow-a")
                .description("Test flow")
                .scope("organization")
                .flowYaml("id: flow-a\n")
                .approvedBy("dave")
                .approvedAt(APPROVED_AT)
                .savedBy("alice")
                .savedAt(Instant.now())
                .build();

        writer.writeFlowFiles(repoPath, "flows/flow-a/1.0", flow, "main");

        String metadata = Files.readString(repoPath.resolve("flows/flow-a/1.0/metadata.yaml"), StandardCharsets.UTF_8);
        Assertions.assertTrue(metadata.contains("approved_by: \"dave\""),
                "artifact of record must name the approver, got:\n" + metadata);
        Assertions.assertTrue(metadata.contains("approved_at: \"" + APPROVED_AT + "\""),
                "artifact of record must carry the real approval time, got:\n" + metadata);
    }
}
