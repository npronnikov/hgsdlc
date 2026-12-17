package ru.hgd.sdlc.application.publication;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.port.out.CatalogPublicationStateStore;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationApproval;
import ru.hgd.sdlc.domain.publication.PublicationDecision;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

class PublicationTxServiceTest {

    private static final Instant APPROVED_AT = Instant.parse("2026-09-24T10:15:30Z");

    private PublicationRepository publicationRepository;
    private SkillRepository skillRepository;
    private SubagentRepository subagentRepository;
    private WorkflowRepository workflowRepository;
    private PublicationTxService service;

    @BeforeEach
    void setUp() {
        publicationRepository = Mockito.mock(PublicationRepository.class);
        skillRepository = Mockito.mock(SkillRepository.class);
        subagentRepository = Mockito.mock(SubagentRepository.class);
        workflowRepository = Mockito.mock(WorkflowRepository.class);
        Mockito.when(skillRepository.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(subagentRepository.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(workflowRepository.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        service = new PublicationTxService(
                publicationRepository, skillRepository, subagentRepository, workflowRepository,
                Mockito.mock(SystemSettingStore.class), Mockito.mock(CatalogScmProviderResolver.class),
                Mockito.mock(CatalogPublicationStateStore.class), Mockito.mock(ru.hgd.sdlc.application.settings.CatalogOperations.class));
    }

    @Test
    void startSkillPublishStampsApproverFromLatestApproveRow() {
        PublicationRequest request = approvedSkillRequest();
        SkillVersion skill = pendingSkill("skill-a", "1.0");
        // Desc order: a newer REJECT must be skipped, the latest APPROVE wins.
        stubApprovals(
                approval(request.getId(), "carol", PublicationDecision.REJECT, APPROVED_AT.plusSeconds(60)),
                approval(request.getId(), "bob", PublicationDecision.APPROVE, APPROVED_AT));

        service.startSkillPublish(skill, request, "bob");

        Assertions.assertEquals("bob", skill.getApprovedBy(),
                "the instance handed to the YAML-writing pipeline must already carry the approver");
        Assertions.assertEquals(APPROVED_AT, skill.getApprovedAt(),
                "approvedAt must be the real approval time, not the publish time");
        Assertions.assertEquals(PublicationStatus.PUBLISHING, skill.getPublicationStatus());
        Mockito.verify(skillRepository).save(Mockito.same(skill));
    }

    @Test
    void startSubagentPublishStampsApproverFromLatestApproveRow() {
        PublicationRequest request = approvedSkillRequest();
        SubagentVersion subagent = pendingSubagent("subagent-a", "1.0");
        stubApprovals(approval(request.getId(), "bob", PublicationDecision.APPROVE, APPROVED_AT));

        service.startSubagentPublish(subagent, request, "bob");

        Assertions.assertEquals("bob", subagent.getApprovedBy());
        Assertions.assertEquals(APPROVED_AT, subagent.getApprovedAt());
        Mockito.verify(subagentRepository).save(Mockito.same(subagent));
    }

    @Test
    void startFlowPublishStampsApproverFromLatestApproveRow() {
        PublicationRequest request = approvedSkillRequest();
        FlowVersion flow = pendingFlow("flow-a", "1.0");
        stubApprovals(approval(request.getId(), "bob", PublicationDecision.APPROVE, APPROVED_AT));

        service.startFlowPublish(flow, request, "bob");

        Assertions.assertEquals("bob", flow.getApprovedBy());
        Assertions.assertEquals(APPROVED_AT, flow.getApprovedAt());
        Mockito.verify(workflowRepository).save(Mockito.same(flow));
    }

    @Test
    void startSkillPublishKeepsExistingStampOnRetry() {
        PublicationRequest request = approvedSkillRequest();
        SkillVersion skill = pendingSkill("skill-retry", "1.0");
        skill.setApprovedBy("bob");
        skill.setApprovedAt(APPROVED_AT);
        stubApprovals(approval(request.getId(), "carol", PublicationDecision.APPROVE, APPROVED_AT.plusSeconds(600)));

        service.startSkillPublish(skill, request, "carol");

        Assertions.assertEquals("bob", skill.getApprovedBy(), "retry must not overwrite the original approval");
        Assertions.assertEquals(APPROVED_AT, skill.getApprovedAt());
    }

    @Test
    void startSkillPublishDoesNotStampWithoutApproveRow() {
        PublicationRequest request = approvedSkillRequest();
        SkillVersion skill = pendingSkill("skill-noapprove", "1.0");
        stubApprovals(approval(request.getId(), "carol", PublicationDecision.REJECT, APPROVED_AT));

        service.startSkillPublish(skill, request, "carol");

        Assertions.assertNull(skill.getApprovedBy(), "no fabricated approver without a real APPROVE row");
        Assertions.assertNull(skill.getApprovedAt());
    }

    private void stubApprovals(PublicationApproval... rows) {
        Mockito.when(publicationRepository.findApprovalsByRequestIdOrderByCreatedAtDesc(Mockito.any()))
                .thenReturn(List.of(rows));
    }

    private PublicationRequest approvedSkillRequest() {
        Instant now = Instant.now();
        PublicationRequest request = PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.SKILL)
                .entityId("skill-a")
                .version("1.0")
                .canonicalName("skill-a@1.0")
                .author("alice")
                .status(PublicationStatus.APPROVED)
                .approvalCount(1)
                .requiredApprovals(1)
                .createdAt(now)
                .updatedAt(now)
                .build();
        Mockito.when(publicationRepository.lockRequest(request.getEntityType(), request.getEntityId(), request.getVersion()))
                .thenReturn(java.util.Optional.of(request));
        Mockito.when(publicationRepository.transitionIfCurrent(
                Mockito.eq(request.getId()), Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(1);
        Mockito.when(publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()))
                .thenReturn(List.of());
        Mockito.when(publicationRepository.saveJob(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        return request;
    }

    private PublicationApproval approval(UUID requestId, String approver, PublicationDecision decision, Instant createdAt) {
        return PublicationApproval.builder()
                .id(UUID.randomUUID())
                .requestId(requestId)
                .approver(approver)
                .decision(decision)
                .comment(decision.name().toLowerCase())
                .createdAt(createdAt)
                .build();
    }

    private SkillVersion pendingSkill(String skillId, String version) {
        return SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId(skillId)
                .version(version)
                .canonicalName(skillId + "@" + version)
                .name(skillId)
                .description("Test skill")
                .scope("organization")
                .skillMarkdown("# " + skillId + "\n")
                .savedBy("alice")
                .savedAt(Instant.now())
                .build();
    }

    private SubagentVersion pendingSubagent(String subagentId, String version) {
        return SubagentVersion.builder()
                .id(UUID.randomUUID())
                .subagentId(subagentId)
                .version(version)
                .canonicalName(subagentId + "@" + version)
                .name(subagentId)
                .description("Test subagent")
                .scope("organization")
                .definitionContent("# " + subagentId + "\n")
                .savedBy("alice")
                .savedAt(Instant.now())
                .build();
    }

    private FlowVersion pendingFlow(String flowId, String version) {
        return FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId(flowId)
                .version(version)
                .canonicalName(flowId + "@" + version)
                .title(flowId)
                .description("Test flow")
                .scope("organization")
                .flowYaml("id: " + flowId + "\n")
                .savedBy("alice")
                .savedAt(Instant.now())
                .build();
    }
}
