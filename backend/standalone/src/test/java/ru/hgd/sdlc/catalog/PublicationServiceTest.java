package ru.hgd.sdlc.catalog;

import ru.hgd.sdlc.application.publication.port.out.CatalogPublicationExecution;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.publication.PublicationPipeline;
import ru.hgd.sdlc.application.publication.DirectFlowPublicationService;
import ru.hgd.sdlc.application.publication.PublicationRequestService;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.settings.port.out.CatalogPublicationStateStore;
import ru.hgd.sdlc.application.publication.PublicationTxService;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentApprovalStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.publication.PublicationApproval;
import ru.hgd.sdlc.domain.publication.PublicationDecision;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class PublicationServiceTest {

    private PublicationRepository mockPublicationRepository;
    private WorkflowRepository mockWorkflowRepository;
    private SkillRepository mockSkillRepository;
    private SubagentRepository mockSubagentRepository;
    private PublicationPipeline mockPipeline;
    private PublicationService service;

    @BeforeEach
    void setUp() {
        mockPublicationRepository = Mockito.mock(PublicationRepository.class);
        mockWorkflowRepository = Mockito.mock(WorkflowRepository.class);
        mockSkillRepository = Mockito.mock(SkillRepository.class);
        mockSubagentRepository = Mockito.mock(SubagentRepository.class);
        mockPipeline = Mockito.mock(PublicationPipeline.class);
        FlowYamlParser parser = Mockito.mock(FlowYamlParser.class);
        service = new PublicationService(
                mockPublicationRepository,
                mockSkillRepository,
                mockSubagentRepository,
                mockWorkflowRepository,
                parser,
                Mockito.mock(McpFlowReferenceValidator.class),
                Optional.of(mockPipeline),
                Mockito.mock(PublicationTxService.class),
                new PublicationRequestService(mockPublicationRepository, Mockito.mock(CatalogPublicationStateStore.class)),
                new DirectFlowPublicationService(mockPublicationRepository, mockWorkflowRepository, parser),
                Mockito.mock(ru.hgd.sdlc.application.settings.CatalogOperations.class)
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

        CatalogPublicationExecution.PublishResult pipelineResult =
                new CatalogPublicationExecution.PublishResult(null, null, null, "db", false);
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
        stubPendingFlow("author-user");

        FlowVersion result = service.withdrawFlowPublication("my-flow", "0.1", user("author-user"));

        // Переход атомарный и защищён текущим статусом, а не blind save.
        Mockito.verify(mockPublicationRepository).transitionIfCurrent(
                Mockito.any(), Mockito.any(),
                Mockito.eq(List.of(PublicationStatus.PENDING_APPROVAL)),
                Mockito.eq(PublicationStatus.DRAFT));

        Assertions.assertEquals(FlowStatus.DRAFT, result.getStatus());
        Assertions.assertEquals(PublicationStatus.DRAFT, result.getPublicationStatus());
        Assertions.assertEquals(FlowApprovalStatus.DRAFT, result.getApprovalStatus());
        Assertions.assertNull(result.getLastPublishError());
    }

    @Test
    void withdrawFlowPublicationWritesAuditTrail() {
        stubPendingFlow("author-user");

        service.withdrawFlowPublication("my-flow", "0.1", user("author-user"));

        ArgumentCaptor<PublicationApproval> approvalCaptor = ArgumentCaptor.forClass(PublicationApproval.class);
        Mockito.verify(mockPublicationRepository).saveApproval(approvalCaptor.capture());
        Assertions.assertEquals(PublicationDecision.WITHDRAW, approvalCaptor.getValue().getDecision());
        Assertions.assertEquals("author-user", approvalCaptor.getValue().getApprover());
    }

    @Test
    void withdrawFlowPublicationByApproverIsAllowed() {
        stubPendingFlow("author-user");

        FlowVersion result = service.withdrawFlowPublication(
                "my-flow", "0.1", user("fc-user", Role.FLOW_CONFIGURATOR));

        Assertions.assertEquals(PublicationStatus.DRAFT, result.getPublicationStatus());
    }

    @Test
    void withdrawFlowPublicationByOtherUserIsForbidden() {
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.FLOW, "my-flow", "0.1"))
                .thenReturn(Optional.of(pendingFlowRequest("author-user")));

        // Отказ по правам — 403, а не 400: клиенты отличают его от ошибки валидации.
        Assertions.assertThrows(
                ForbiddenException.class,
                () -> service.withdrawFlowPublication("my-flow", "0.1", user("someone-else")));
        Mockito.verify(mockPublicationRepository, Mockito.never()).transitionIfCurrent(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(mockWorkflowRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void withdrawMissingRequestIsForbiddenForNonApprover() {
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.FLOW, "my-flow", "0.1"))
                .thenReturn(Optional.empty());

        // Не 404: иначе посторонний перебором узнаёт, какие версии ждут аппрува.
        Assertions.assertThrows(
                ForbiddenException.class,
                () -> service.withdrawFlowPublication("my-flow", "0.1", user("someone-else")));
    }

    @Test
    void withdrawMissingRequestIsNotFoundForApprover() {
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.FLOW, "my-flow", "0.1"))
                .thenReturn(Optional.empty());

        Assertions.assertThrows(
                NotFoundException.class,
                () -> service.withdrawFlowPublication("my-flow", "0.1", user("fc-user", Role.FLOW_CONFIGURATOR)));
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
        Mockito.verify(mockPublicationRepository, Mockito.never()).transitionIfCurrent(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void withdrawLosingRaceWithApproveConflicts() {
        stubPendingFlow("author-user");
        // Параллельный approve уже забрал заявку — атомарный переход не находит PENDING_APPROVAL.
        Mockito.when(mockPublicationRepository.transitionIfCurrent(
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(0);

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.withdrawFlowPublication("my-flow", "0.1", user("author-user")));
        Mockito.verify(mockWorkflowRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void withdrawSkillPublicationReturnsEntityToDraft() {
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.SKILL, "my-skill", "0.1"))
                .thenReturn(Optional.of(pendingRequest(PublicationEntityType.SKILL, "my-skill", "author-user")));
        Mockito.when(mockPublicationRepository.transitionIfCurrent(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(1);
        Mockito.when(mockSkillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("my-skill", "0.1"))
                .thenReturn(Optional.of(SkillVersion.builder()
                        .id(UUID.randomUUID())
                        .skillId("my-skill")
                        .version("0.1")
                        .status(SkillStatus.DRAFT)
                        .approvalStatus(SkillApprovalStatus.PENDING_APPROVAL)
                        .publicationStatus(PublicationStatus.PENDING_APPROVAL)
                        .lastPublishError("previous failure")
                        .savedAt(Instant.now())
                        .savedBy("author-user")
                        .build()));
        Mockito.when(mockSkillRepository.save(Mockito.any())).thenAnswer((call) -> call.getArgument(0));

        SkillVersion result = service.withdrawSkillPublication("my-skill", "0.1", user("author-user"));

        // Ровно эти три поля снимают блокировку SkillService.ensureDraftIsEditable.
        Assertions.assertEquals(SkillStatus.DRAFT, result.getStatus());
        Assertions.assertEquals(SkillApprovalStatus.DRAFT, result.getApprovalStatus());
        Assertions.assertEquals(PublicationStatus.DRAFT, result.getPublicationStatus());
        Assertions.assertNull(result.getLastPublishError());
    }

    @Test
    void withdrawSubagentPublicationReturnsEntityToDraft() {
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.SUBAGENT, "my-agent", "0.1"))
                .thenReturn(Optional.of(pendingRequest(PublicationEntityType.SUBAGENT, "my-agent", "author-user")));
        Mockito.when(mockPublicationRepository.transitionIfCurrent(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(1);
        Mockito.when(mockSubagentRepository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc("my-agent", "0.1"))
                .thenReturn(Optional.of(SubagentVersion.builder()
                        .id(UUID.randomUUID())
                        .subagentId("my-agent")
                        .version("0.1")
                        .status(SubagentStatus.DRAFT)
                        .approvalStatus(SubagentApprovalStatus.PENDING_APPROVAL)
                        .publicationStatus(PublicationStatus.PENDING_APPROVAL)
                        .lastPublishError("previous failure")
                        .savedAt(Instant.now())
                        .savedBy("author-user")
                        .build()));
        Mockito.when(mockSubagentRepository.save(Mockito.any())).thenAnswer((call) -> call.getArgument(0));

        SubagentVersion result = service.withdrawSubagentPublication("my-agent", "0.1", user("author-user"));

        Assertions.assertEquals(SubagentStatus.DRAFT, result.getStatus());
        Assertions.assertEquals(SubagentApprovalStatus.DRAFT, result.getApprovalStatus());
        Assertions.assertEquals(PublicationStatus.DRAFT, result.getPublicationStatus());
        Assertions.assertNull(result.getLastPublishError());
    }

    private void stubPendingFlow(String author) {
        Mockito.when(mockPublicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                        PublicationEntityType.FLOW, "my-flow", "0.1"))
                .thenReturn(Optional.of(pendingFlowRequest(author)));
        Mockito.when(mockPublicationRepository.transitionIfCurrent(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(1);
        Mockito.when(mockWorkflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc("my-flow", "0.1"))
                .thenReturn(Optional.of(pendingFlow()));
        Mockito.when(mockWorkflowRepository.save(Mockito.any())).thenAnswer((call) -> call.getArgument(0));
    }

    private static PublicationRequest pendingRequest(PublicationEntityType type, String entityId, String author) {
        return PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(type)
                .entityId(entityId)
                .version("0.1")
                .canonicalName(entityId + "@0.1")
                .author(author)
                .status(PublicationStatus.PENDING_APPROVAL)
                .approvalCount(0)
                .requiredApprovals(1)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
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
