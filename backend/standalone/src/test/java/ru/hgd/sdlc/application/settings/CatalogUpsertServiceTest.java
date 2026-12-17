package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;

import java.util.List;
import java.util.Map;
import java.util.Optional;

class CatalogUpsertServiceTest {

    @Test
    void upsertSubagentAllowsMetadataWithoutPlatformCode() {
        SubagentRepository subagentRepository = Mockito.mock(SubagentRepository.class);
        Mockito.when(subagentRepository.findFirstByCanonicalName("reviewer@1.0")).thenReturn(Optional.empty());
        Mockito.when(subagentRepository.save(Mockito.any(SubagentVersion.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        CatalogUpsertService service = new CatalogUpsertService(
                Mockito.mock(SkillRepository.class),
                subagentRepository,
                Mockito.mock(WorkflowRepository.class),
                Mockito.mock(SkillPackageService.class),
                new CatalogValidationService(
                        Mockito.mock(FlowYamlParser.class),
                        Mockito.mock(JsonSchemaValidator.class)
                )
        );
        ParsedMetadata metadata = new ParsedMetadata(
                "subagent",
                "reviewer",
                "1.0",
                "reviewer@1.0",
                "Reviewer",
                "subagents/reviewer/1.0",
                "# Reviewer",
                "abc123",
                List.of(),
                Map.of(
                        "coding_agent", "qwen",
                        "team_code", "TEAM",
                        "scope", "team"
                )
        );

        UpsertOutcome outcome = service.upsertSubagent(metadata, "admin");

        Assertions.assertEquals(1, outcome.inserted());
        ArgumentCaptor<SubagentVersion> captor = ArgumentCaptor.forClass(SubagentVersion.class);
        Mockito.verify(subagentRepository).save(captor.capture());
        SubagentVersion saved = captor.getValue();
        Assertions.assertEquals("reviewer", saved.getSubagentId());
        Assertions.assertEquals(SubagentStatus.PUBLISHED, saved.getStatus());
        Assertions.assertNull(saved.getPlatformCode());
    }

    @Test
    void pullRemoteCannotOverwriteLocalDraftOfTheSameVersion() {
        SubagentRepository subagents = Mockito.mock(SubagentRepository.class);
        var draft = SubagentVersion.builder().canonicalName("reviewer@1.0").status(SubagentStatus.DRAFT)
                .definitionContent("local edits").checksum("local").build();
        Mockito.when(subagents.findFirstByCanonicalName("reviewer@1.0")).thenReturn(Optional.of(draft));
        CatalogUpsertService service = new CatalogUpsertService(Mockito.mock(SkillRepository.class), subagents,
                Mockito.mock(WorkflowRepository.class), Mockito.mock(SkillPackageService.class),
                new CatalogValidationService(Mockito.mock(FlowYamlParser.class), Mockito.mock(JsonSchemaValidator.class)));
        ParsedMetadata metadata = new ParsedMetadata("subagent", "reviewer", "1.0", "reviewer@1.0", "Reviewer",
                "subagents/reviewer/1.0", "remote content", "remote", List.of(), Map.of("coding_agent", "qwen"));

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.upsertSubagent(metadata, "admin"));
        Assertions.assertEquals("local edits", draft.getDefinitionContent());
        Mockito.verify(subagents, Mockito.never()).save(Mockito.any());
    }

}
