package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.PublicationPipeline;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.publication.PublicationTxService;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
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

    // ── T1: withdraw ─────────────────────────────────────────────────────────

    @Test
    void withdrawFlowPublicationByAuthorReturnsRequestAndEntityToDraft() {
        PublicationRequest request = pendingFlowRequest("author-user");
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.FLOW, "my-flow", "0.1"))
                .thenReturn(Optional.of(request));
        Mockito.when(mockWorkflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc("my-flow", "0.1"))
                .thenReturn(Optional.of(pendingFlow()));
        Mockito.when(mockWorkflowRepository.save(Mockito.any())).thenAnswer((call) -> call.getArgument(0));

        FlowVersion result = service.withdrawFlowPublication("my-flow", "0.1", user("author-user"));

        ArgumentCaptor<PublicationRequest> requestCaptor = ArgumentCaptor.forClass(PublicationRequest.class);
        Mockito.verify(mockPublicationRepository).saveRequest(requestCaptor.capture());
        Assertions.assertEquals(PublicationStatus.DRAFT, requestCaptor.getValue().getStatus());
        Assertions.assertNull(requestCaptor.getValue().getLastError());

        Assertions.assertEquals(FlowStatus.DRAFT, result.getStatus());
        Assertions.assertEquals(PublicationStatus.DRAFT, result.getPublicationStatus());
        Assertions.assertEquals(FlowApprovalStatus.DRAFT, result.getApprovalStatus());
        Assertions.assertNull(result.getLastPublishError());
    }

    @Test
    void withdrawFlowPublicationByApproverIsAllowed() {
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.FLOW, "my-flow", "0.1"))
                .thenReturn(Optional.of(pendingFlowRequest("author-user")));
        Mockito.when(mockWorkflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc("my-flow", "0.1"))
                .thenReturn(Optional.of(pendingFlow()));
        Mockito.when(mockWorkflowRepository.save(Mockito.any())).thenAnswer((call) -> call.getArgument(0));

        FlowVersion result = service.withdrawFlowPublication(
                "my-flow", "0.1", user("fc-user", Role.FLOW_CONFIGURATOR));

        Assertions.assertEquals(PublicationStatus.DRAFT, result.getPublicationStatus());
    }

    @Test
    void withdrawFlowPublicationByOtherUserIsRejected() {
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.FLOW, "my-flow", "0.1"))
                .thenReturn(Optional.of(pendingFlowRequest("author-user")));

        Assertions.assertThrows(
                ValidationException.class,
                () -> service.withdrawFlowPublication("my-flow", "0.1", user("someone-else")));
        Mockito.verify(mockPublicationRepository, Mockito.never()).saveRequest(Mockito.any());
        Mockito.verify(mockWorkflowRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void withdrawFlowPublicationRequiresPendingRequest() {
        PublicationRequest published = pendingFlowRequest("author-user");
        published.setStatus(PublicationStatus.PUBLISHED);
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.FLOW, "my-flow", "0.1"))
                .thenReturn(Optional.of(published));

        Assertions.assertThrows(
                ValidationException.class,
                () -> service.withdrawFlowPublication("my-flow", "0.1", user("author-user")));
        Mockito.verify(mockPublicationRepository, Mockito.never()).saveRequest(Mockito.any());
    }

    private static PublicationRequest pendingFlowRequest(String author) {
        return PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.FLOW)
                .entityId("my-flow")
                .version("0.1")
                .canonicalName("my-flow@0.1")
                .author(author)
                .status(PublicationStatus.PENDING_APPROVAL)
                .approvalCount(0)
                .requiredApprovals(1)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private static FlowVersion pendingFlow() {
        return FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("0.1")
                .canonicalName("my-flow@0.1")
                .status(FlowStatus.DRAFT)
                .approvalStatus(FlowApprovalStatus.PENDING_APPROVAL)
                .publicationStatus(PublicationStatus.PENDING_APPROVAL)
                .lastPublishError("previous failure")
                .savedAt(Instant.now())
                .savedBy("author-user")
                .build();
    }

    private static User user(String username, Role... roles) {
        return User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .roles(Set.of(roles))
                .build();
    }
}
