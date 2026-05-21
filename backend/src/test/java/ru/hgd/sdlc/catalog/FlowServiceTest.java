package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.workflow.FlowService;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.command.SaveFlowCommand;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

class FlowServiceTest {

    private WorkflowRepository repository;
    private FlowService service;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(WorkflowRepository.class);
        service = new FlowService(
                repository,
                Mockito.mock(RuleRepository.class),
                Mockito.mock(SkillRepository.class),
                Mockito.mock(FlowYamlParser.class),
                Mockito.mock(FlowValidator.class),
                Mockito.mock(PublicationService.class),
                Mockito.mock(ClockPort.class)
        );
    }

    @Test
    void saveRejectsBlankFlowYaml() {
        SaveFlowCommand command = new SaveFlowCommand(
                "my-flow", "my-flow", "claude", null, "BACK",
                null, null, null, "organization", null,
                null, null, null, null, "",
                false, false, null, 0L, null
        );

        Assertions.assertThrows(ValidationException.class, () -> service.save(command));
    }

    @Test
    void listLatestPrefersPublishedOverDraft() {
        UUID publishedId = UUID.randomUUID();
        UUID draftId = UUID.randomUUID();
        Instant now = Instant.now();

        FlowVersion published = FlowVersion.builder()
                .id(publishedId)
                .flowId("my-flow")
                .version("1.0")
                .status(FlowStatus.PUBLISHED)
                .savedAt(now)
                .savedBy("admin")
                .build();
        FlowVersion draft = FlowVersion.builder()
                .id(draftId)
                .flowId("my-flow")
                .version("1.1")
                .status(FlowStatus.DRAFT)
                .savedAt(now.minusSeconds(10))
                .savedBy("admin")
                .build();

        Mockito.when(repository.findAllByOrderBySavedAtDesc()).thenReturn(List.of(published, draft));

        List<FlowVersion> result = service.listLatest();

        Assertions.assertEquals(1, result.size());
        Assertions.assertEquals(publishedId, result.get(0).getId());
        Assertions.assertEquals(FlowStatus.PUBLISHED, result.get(0).getStatus());
    }
}
