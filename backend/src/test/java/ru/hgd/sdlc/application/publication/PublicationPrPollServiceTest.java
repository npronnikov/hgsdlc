package ru.hgd.sdlc.application.publication;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.CatalogOwnerUnavailableException;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class PublicationPrPollServiceTest {
    @org.junit.jupiter.api.Test
    void nonOwnerDoesNotInspectPublicationRequests() {
        var publications = mock(PublicationRepository.class);
        var mirror = mock(CatalogMirrorAccess.class);
        when(mirror.tryAcquire(null)).thenThrow(new CatalogOwnerUnavailableException());

        new PublicationPrPollService(publications, null, null, null, null, null, null, mirror).pollPrMergeStatus();

        verifyNoInteractions(publications);
    }

    @ParameterizedTest
    @CsvSource({
            ", original-sha",
            "'', original-sha",
            "'   ', original-sha",
            "verified-merged-sha, verified-merged-sha"
    })
    void mergedPublicationsUpdateShaOnlyWhenProvided(String mergedSha, String expectedSha) throws Exception {
        PublicationRepository publications = mock(PublicationRepository.class);
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        WorkflowRepository workflows = mock(WorkflowRepository.class);
        SettingsRepository settings = mock(SettingsRepository.class);
        CatalogScmProviderResolver resolver = mock(CatalogScmProviderResolver.class);
        ScmPrService scm = mock(ScmPrService.class);
        ScmApiClientRouter registry = new ScmApiClientRouter(List.of(new GitlabScmApiClient(ScmProviderTestProperties.create())));
        String apiBase = "https://gitlab.example.com";
        String prUrl = "https://gitlab.example.com/group/catalog/-/merge_requests/42";
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setScmProvider("gitlab");
        provider.setApiBaseUrl(apiBase);
        provider.setApiToken("secret");
        provider.setUsername("bot");
        when(resolver.resolveRequired()).thenReturn(provider);
        PrCoordinates coordinates = new PrCoordinates("group", "catalog", 42);
        when(scm.parsePrUrl(prUrl)).thenReturn(coordinates);
        when(scm.fetchPrState(coordinates, "secret", "gitlab", apiBase, "bot"))
                .thenReturn(new PrState(true, true, mergedSha));
        List<PublicationRequest> requests = List.of(PublicationEntityType.SKILL, PublicationEntityType.SUBAGENT, PublicationEntityType.FLOW)
                .stream().map(type -> PublicationRequest.builder().id(UUID.randomUUID()).entityType(type)
                        .entityId("catalog-item").version("1.0").status(PublicationStatus.PUBLISHING).build()).toList();
        when(publications.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PUBLISHING)).thenReturn(requests);
        for (PublicationRequest request : requests) {
            when(publications.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()))
                    .thenReturn(List.of(PublicationJob.builder().prUrl(prUrl).build()));
        }
        SkillVersion skill = new SkillVersion();
        skill.setPublishedCommitSha("original-sha");
        skill.setChecksum("checksum");
        SubagentVersion subagent = new SubagentVersion();
        subagent.setPublishedCommitSha("original-sha");
        subagent.setChecksum("checksum");
        FlowVersion flow = new FlowVersion();
        flow.setPublishedCommitSha("original-sha");
        flow.setChecksum("checksum");
        when(skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0")).thenReturn(Optional.of(skill));
        when(subagents.findFirstBySubagentIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0")).thenReturn(Optional.of(subagent));
        when(workflows.findFirstByFlowIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0")).thenReturn(Optional.of(flow));
        // completePrMerge re-reads the request and CAS-transitions PUBLISHING→PUBLISHED.
        for (PublicationRequest request : requests) {
            when(publications.findRequestByEntityTypeAndEntityIdAndVersion(
                    request.getEntityType(), request.getEntityId(), request.getVersion()))
                    .thenReturn(Optional.of(request));
        }
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(1);

        var mirror = mock(CatalogMirrorAccess.class);
        when(mirror.tryAcquire(null)).thenReturn(Optional.of(mock(CatalogMirrorAccess.Lease.class)));
        new PublicationPrPollService(publications, resolver, settings,
                mock(CatalogGitClient.class), registry, scm,
                new PublicationTxService(publications, skills, subagents, workflows), mirror).pollPrMergeStatus();

        assertEquals(expectedSha, skill.getPublishedCommitSha());
        assertEquals(expectedSha, subagent.getPublishedCommitSha());
        assertEquals(expectedSha, flow.getPublishedCommitSha());
        // The CAS UPDATE persists the request status/updatedAt/lastError itself; the in-memory
        // snapshot is deliberately NOT mutated anymore, so we pin the DB-bound transition instead.
        verify(publications, times(requests.size()))
                .transitionIfCurrent(any(), any(), any(), eq(PublicationStatus.PUBLISHED));
    }

    /**
     * Audit defect H4: the entity save used to be a SECOND independent commit after the
     * request — its failure left the request PUBLISHED with the version stuck PUBLISHING
     * forever (no UI exit, mergeCommitSha lost). Now both writes share one REQUIRES_NEW
     * transaction, so a mid-way failure rolls the request back to PUBLISHING and the next
     * poll iteration retries the whole transition. This unit test pins the orchestration
     * shape: the exception propagates OUT of completePrMerge (nothing is swallowed), and
     * nothing half-finalized is persisted beyond what the mocks record.
     */
    @org.junit.jupiter.api.Test
    void completePrMergeFailurePropagatesWithoutSilentHalfFinalize() {
        PublicationRepository publications = mock(PublicationRepository.class);
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        WorkflowRepository workflows = mock(WorkflowRepository.class);
        PublicationRequest request = PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.SKILL)
                .entityId("catalog-item")
                .version("1.0")
                .status(PublicationStatus.PUBLISHING)
                .build();
        when(publications.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "catalog-item", "1.0")).thenReturn(Optional.of(request));
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(1);
        SkillVersion skill = new SkillVersion();
        skill.setSkillId("catalog-item");
        skill.setVersion("1.0");
        when(skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0"))
                .thenReturn(Optional.of(skill));
        doThrow(new IllegalStateException("db down mid-merge"))
                .when(skills).save(any(SkillVersion.class));

        PublicationTxService txService = new PublicationTxService(publications, skills, subagents, workflows);

        // Must propagate (not be swallowed): the surrounding REQUIRES_NEW rolls BOTH writes
        // back, and the poll iteration logs it and retries the whole CAS transition next time.
        // (In-memory mutation is irrelevant — the loop always re-reads from the database.)
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> txService.completePrMerge(request, "main", "merged-sha"));
    }

    /** CAS loses (0 rows, another scheduler won) → nothing is written at all. */
    @org.junit.jupiter.api.Test
    void completePrMergeIsIdempotentWhenCasLoses() {
        PublicationRepository publications = mock(PublicationRepository.class);
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        WorkflowRepository workflows = mock(WorkflowRepository.class);
        PublicationRequest request = PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.SKILL)
                .entityId("catalog-item")
                .version("1.0")
                .status(PublicationStatus.PUBLISHING)
                .build();
        when(publications.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "catalog-item", "1.0")).thenReturn(Optional.of(request));
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(0);

        new PublicationTxService(publications, skills, subagents, workflows)
                .completePrMerge(request, "main", "merged-sha");

        verify(publications, never()).saveRequest(any());
        verify(skills, never()).save(any());
        org.junit.jupiter.api.Assertions.assertEquals(PublicationStatus.PUBLISHING, request.getStatus());
    }

    /**
     * Adversarial-review fix: the PR path never passes through completeSkillPublish (it runs
     * with awaitingMerge=true), which is where the direct path stamps approvedBy/approvedAt —
     * so completePrMerge must take them from the PublicationApproval record. Stamps only the
     * latest APPROVE decision and never overwrites already-present values.
     */
    @org.junit.jupiter.api.Test
    void completePrMergeStampsApproverFromLatestApproveDecision() {
        PublicationRepository publications = mock(PublicationRepository.class);
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        WorkflowRepository workflows = mock(WorkflowRepository.class);
        PublicationRequest request = PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.SKILL)
                .entityId("catalog-item")
                .version("1.0")
                .status(PublicationStatus.PUBLISHING)
                .build();
        when(publications.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "catalog-item", "1.0")).thenReturn(Optional.of(request));
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(1);
        java.time.Instant rejectedAt = java.time.Instant.parse("2026-09-20T10:00:00Z");
        java.time.Instant approvedAt = java.time.Instant.parse("2026-09-21T10:00:00Z");
        // Newest first (OrderByCreatedAtDesc): a late REJECT must not win over the APPROVE.
        when(publications.findApprovalsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(
                ru.hgd.sdlc.domain.publication.PublicationApproval.builder()
                        .id(UUID.randomUUID()).requestId(request.getId())
                        .approver("reviewer").decision(ru.hgd.sdlc.domain.publication.PublicationDecision.REJECT)
                        .createdAt(rejectedAt).build(),
                ru.hgd.sdlc.domain.publication.PublicationApproval.builder()
                        .id(UUID.randomUUID()).requestId(request.getId())
                        .approver("approver-admin").decision(ru.hgd.sdlc.domain.publication.PublicationDecision.APPROVE)
                        .createdAt(approvedAt).build()));
        SkillVersion skill = new SkillVersion();
        skill.setSkillId("catalog-item");
        skill.setVersion("1.0");
        when(skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0"))
                .thenReturn(Optional.of(skill));

        new PublicationTxService(publications, skills, subagents, workflows)
                .completePrMerge(request, "main", "merged-sha");

        org.junit.jupiter.api.Assertions.assertEquals("approver-admin", skill.getApprovedBy());
        org.junit.jupiter.api.Assertions.assertEquals(approvedAt, skill.getApprovedAt());
        org.junit.jupiter.api.Assertions.assertEquals(SkillStatus.PUBLISHED, skill.getStatus());
    }

    /** FLOW twin of the skill test above: same APPROVE-wins stamping on the flow branch. */
    @org.junit.jupiter.api.Test
    void completePrMergeStampsApproverFromLatestApproveDecisionForFlow() {
        PublicationRepository publications = mock(PublicationRepository.class);
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        WorkflowRepository workflows = mock(WorkflowRepository.class);
        PublicationRequest request = PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.FLOW)
                .entityId("catalog-item")
                .version("1.0")
                .status(PublicationStatus.PUBLISHING)
                .build();
        when(publications.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.FLOW, "catalog-item", "1.0")).thenReturn(Optional.of(request));
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(1);
        java.time.Instant rejectedAt = java.time.Instant.parse("2026-09-20T10:00:00Z");
        java.time.Instant approvedAt = java.time.Instant.parse("2026-09-21T10:00:00Z");
        // Newest first (OrderByCreatedAtDesc): a late REJECT must not win over the APPROVE.
        when(publications.findApprovalsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(
                ru.hgd.sdlc.domain.publication.PublicationApproval.builder()
                        .id(UUID.randomUUID()).requestId(request.getId())
                        .approver("reviewer").decision(ru.hgd.sdlc.domain.publication.PublicationDecision.REJECT)
                        .createdAt(rejectedAt).build(),
                ru.hgd.sdlc.domain.publication.PublicationApproval.builder()
                        .id(UUID.randomUUID()).requestId(request.getId())
                        .approver("approver-admin").decision(ru.hgd.sdlc.domain.publication.PublicationDecision.APPROVE)
                        .createdAt(approvedAt).build()));
        FlowVersion flow = new FlowVersion();
        flow.setFlowId("catalog-item");
        flow.setVersion("1.0");
        when(workflows.findFirstByFlowIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0"))
                .thenReturn(Optional.of(flow));

        new PublicationTxService(publications, skills, subagents, workflows)
                .completePrMerge(request, "main", "merged-sha");

        org.junit.jupiter.api.Assertions.assertEquals("approver-admin", flow.getApprovedBy());
        org.junit.jupiter.api.Assertions.assertEquals(approvedAt, flow.getApprovedAt());
        org.junit.jupiter.api.Assertions.assertEquals(FlowStatus.PUBLISHED, flow.getStatus());
    }

    /**
     * Honest fallback: when the request has no APPROVE row, nothing is stamped at all —
     * an approval timestamp fabricated from "now" would lie in the audit trail.
     */
    @org.junit.jupiter.api.Test
    void completePrMergeWithoutApproveRowStampsNoApprover() {
        PublicationRepository publications = mock(PublicationRepository.class);
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        WorkflowRepository workflows = mock(WorkflowRepository.class);
        PublicationRequest request = PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.SKILL)
                .entityId("catalog-item")
                .version("1.0")
                .status(PublicationStatus.PUBLISHING)
                .build();
        when(publications.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "catalog-item", "1.0")).thenReturn(Optional.of(request));
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(1);
        when(publications.findApprovalsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of());
        SkillVersion skill = new SkillVersion();
        skill.setSkillId("catalog-item");
        skill.setVersion("1.0");
        when(skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0"))
                .thenReturn(Optional.of(skill));

        new PublicationTxService(publications, skills, subagents, workflows)
                .completePrMerge(request, "main", "merged-sha");

        org.junit.jupiter.api.Assertions.assertNull(skill.getApprovedBy());
        org.junit.jupiter.api.Assertions.assertNull(skill.getApprovedAt());
        org.junit.jupiter.api.Assertions.assertEquals(SkillStatus.PUBLISHED, skill.getStatus());
    }

    /** Direct-path flow completion stamps the approving actor, mirroring completeSkillPublish. */
    @org.junit.jupiter.api.Test
    void completeFlowPublishStampsApproverWhenNotAwaitingMerge() {
        PublicationRepository publications = mock(PublicationRepository.class);
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        WorkflowRepository workflows = mock(WorkflowRepository.class);
        PublicationRequest request = PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.FLOW)
                .entityId("flow-item")
                .version("1.0")
                .status(PublicationStatus.PUBLISHING)
                .build();
        PublicationJob job = PublicationJob.builder()
                .id(UUID.randomUUID()).requestId(request.getId())
                .entityType(PublicationEntityType.FLOW)
                .entityId("flow-item").version("1.0")
                .status(ru.hgd.sdlc.domain.publication.PublicationJobStatus.RUNNING)
                .step("db_finalize").attemptNo(1)
                .startedAt(java.time.Instant.now()).createdAt(java.time.Instant.now())
                .build();
        FlowVersion flow = new FlowVersion();
        flow.setFlowId("flow-item");
        flow.setVersion("1.0");
        flow.setFlowYaml("start_node_id: review\n");
        when(workflows.findFirstByFlowIdAndVersionOrderBySavedAtDesc("flow-item", "1.0"))
                .thenReturn(Optional.of(flow));
        when(workflows.save(any(FlowVersion.class))).thenAnswer(inv -> inv.getArgument(0));

        FlowVersion published = new PublicationTxService(publications, skills, subagents, workflows)
                .completeFlowPublish(flow, request, job,
                        new PublicationPipeline.PublishResult(null, null, null, "db", false),
                        "approver-admin");

        org.junit.jupiter.api.Assertions.assertEquals("approver-admin", published.getApprovedBy());
        org.junit.jupiter.api.Assertions.assertNotNull(published.getApprovedAt());
        org.junit.jupiter.api.Assertions.assertEquals(FlowStatus.PUBLISHED, published.getStatus());
        org.junit.jupiter.api.Assertions.assertEquals(
                "sha256:" + ru.hgd.sdlc.domain.shared.util.ChecksumUtil.sha256(flow.getFlowYaml()),
                published.getChecksum());
        org.junit.jupiter.api.Assertions.assertEquals(PublicationStatus.PUBLISHED, published.getPublicationStatus());
    }

    /** awaitingMerge=true means the approver stamp still belongs to the PR path, not here. */
    @org.junit.jupiter.api.Test
    void completeFlowPublishDoesNotStampApproverWhileAwaitingMerge() {
        PublicationRepository publications = mock(PublicationRepository.class);
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        WorkflowRepository workflows = mock(WorkflowRepository.class);
        PublicationRequest request = PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.FLOW)
                .entityId("flow-item")
                .version("1.0")
                .status(PublicationStatus.PUBLISHING)
                .build();
        PublicationJob job = PublicationJob.builder()
                .id(UUID.randomUUID()).requestId(request.getId())
                .entityType(PublicationEntityType.FLOW)
                .entityId("flow-item").version("1.0")
                .status(ru.hgd.sdlc.domain.publication.PublicationJobStatus.RUNNING)
                .step("create_pr").attemptNo(1)
                .startedAt(java.time.Instant.now()).createdAt(java.time.Instant.now())
                .build();
        FlowVersion flow = new FlowVersion();
        flow.setFlowId("flow-item");
        flow.setVersion("1.0");
        when(workflows.findFirstByFlowIdAndVersionOrderBySavedAtDesc("flow-item", "1.0"))
                .thenReturn(Optional.of(flow));
        when(workflows.save(any(FlowVersion.class))).thenAnswer(inv -> inv.getArgument(0));

        FlowVersion published = new PublicationTxService(publications, skills, subagents, workflows)
                .completeFlowPublish(flow, request, job,
                        new PublicationPipeline.PublishResult("sha-1", "https://pr/7", 7, "branch-1", true),
                        "approver-admin");

        org.junit.jupiter.api.Assertions.assertNull(published.getApprovedBy());
        org.junit.jupiter.api.Assertions.assertNull(published.getApprovedAt());
        org.junit.jupiter.api.Assertions.assertEquals(PublicationStatus.PUBLISHING, request.getStatus());
    }
}
