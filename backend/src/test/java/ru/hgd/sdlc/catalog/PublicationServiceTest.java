package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.PublicationPipeline;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.publication.PublicationTxService;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;
import java.util.UUID;

class PublicationServiceTest {

    private PublicationRepository mockPublicationRepository;
    private WorkflowRepository mockWorkflowRepository;
    private PublicationPipeline mockPipeline;
    private PublicationService service;

    @BeforeEach
    void setUp() {
        mockPublicationRepository = Mockito.mock(PublicationRepository.class);
        mockWorkflowRepository = Mockito.mock(WorkflowRepository.class);
        mockPipeline = Mockito.mock(PublicationPipeline.class);
        service = new PublicationService(
                mockPublicationRepository,
                Mockito.mock(SkillRepository.class),
                Mockito.mock(SubagentRepository.class),
                Mockito.mock(RuleRepository.class),
                mockWorkflowRepository,
                mockPipeline,
                Mockito.mock(PublicationTxService.class)
        );
    }

    // ── Task 3a: directPublishFlow ───────────────────────────────────────────

    @Test
    void directPublishFlowPublishesEntityWithoutCreatingRequest() throws Exception {
        FlowVersion flow = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("0.1")
                .canonicalName("my-flow@0.1")
                .scope("team")
                .status(FlowStatus.DRAFT)
                .savedAt(Instant.now())
                .savedBy("fc-user")
                .build();

        PublicationPipeline.PublishResult pipelineResult =
                new PublicationPipeline.PublishResult(null, null, null, "db", false);
        Mockito.when(mockPipeline.publishFlow(Mockito.any(), Mockito.any()))
                .thenReturn(pipelineResult);

        FlowVersion published = FlowVersion.builder()
                .id(flow.getId()).flowId("my-flow").version("0.1")
                .status(FlowStatus.PUBLISHED)
                .publicationStatus(PublicationStatus.PUBLISHED)
                .savedAt(Instant.now()).savedBy("fc-user")
                .build();
        Mockito.when(mockWorkflowRepository.save(Mockito.any())).thenReturn(published);

        FlowVersion result = service.directPublishFlow(flow, "fc-user");

        // No PublicationRequest created
        Mockito.verify(mockPublicationRepository, Mockito.never()).saveRequest(Mockito.any());

        // A job was saved
        ArgumentCaptor<PublicationJob> jobCaptor = ArgumentCaptor.forClass(PublicationJob.class);
        Mockito.verify(mockPublicationRepository, Mockito.atLeastOnce()).saveJob(jobCaptor.capture());

        // Entity status is PUBLISHED
        Assertions.assertEquals(FlowStatus.PUBLISHED, result.getStatus());
        Assertions.assertEquals(PublicationStatus.PUBLISHED, result.getPublicationStatus());
    }
}
