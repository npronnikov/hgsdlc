package ru.hgd.sdlc.application.publication;

import ru.hgd.sdlc.application.publication.port.out.CatalogPublicationExecution;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService.CallScope;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.CatalogPrSettingsAdapter;
import ru.hgd.sdlc.application.settings.CatalogOperations;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind;
import ru.hgd.sdlc.application.settings.TemporaryCatalogCheckout;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.port.out.CatalogPublicationStateStore;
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
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.*;

class PublicationPrPollServiceTest {
    private final SystemSettingStore systemSettings = mock(SystemSettingStore.class);
    private final CatalogScmProviderResolver catalogProvider = mock(CatalogScmProviderResolver.class);
    private final CatalogPublicationStateStore catalogPublications = mock(CatalogPublicationStateStore.class);
    private final CatalogOperations operations = mock(CatalogOperations.class);
    private final PublicationService publicationService = mock(PublicationService.class);

    @org.junit.jupiter.api.Test
    void nonOwnerDoesNotInspectPublicationRequests() {
        var publications = mock(PublicationRepository.class);
        when(operations.tryAcquire(Kind.POLL)).thenReturn(Optional.empty());

        new PublicationPrPollService(publications, null, null, null, null, null, operations, publicationService).pollPrMergeStatus();

        verifyNoInteractions(publications);
    }

    @Test
    void savedPrUsesItsOriginalProviderAndTargetAfterCatalogSettingsChange() throws Exception {
        var publications = mock(PublicationRepository.class);
        var settings = mock(SettingsRepository.class);
        var serviceSettings = mock(RuntimeSettingsAssembler.class);
        var runtime = mock(SettingsService.RuntimeSettings.class);
        var resolver = mock(CatalogScmProviderResolver.class);
        var scm = mock(ScmPrService.class);
        var git = mock(CatalogGitClient.class);
        var tx = mock(PublicationTxService.class);
        when(operations.tryAcquire(Kind.POLL)).thenReturn(Optional.of(mock(CatalogOperations.Lease.class)));
        var registry = new ScmApiClientRouter(List.of(new GitlabScmApiClient(ScmProviderTestProperties.create())));
        var original = ScmProviderConfig.builder().id(UUID.randomUUID()).scmProvider("gitlab")
                .apiBaseUrl("https://old-scm.example").apiToken("original-secret").username("original-bot").build();
        var replacement = ScmProviderConfig.builder().id(UUID.randomUUID()).scmProvider("gitlab")
                .apiBaseUrl("https://new-scm.example").apiToken("new-secret").username("new-bot").build();
        when(serviceSettings.getRuntimeSettings()).thenReturn(runtime);
        when(runtime.catalogRepoUrl()).thenReturn("https://old-scm.example/team/catalog.git");
        when(runtime.catalogDefaultBranch()).thenReturn("release");
        when(resolver.resolveRequired()).thenReturn(original, replacement);
        when(resolver.resolveRequired(original.getId())).thenReturn(original);
        String prUrl = "https://old-scm.example/team/catalog/-/merge_requests/42";
        when(scm.createOrFindPullRequest(eq(CallScope.UNSCOPED), anyString(), eq("release"), eq("gitlab"), eq(original.getApiBaseUrl()),
                eq(original.getApiToken()), eq(original.getUsername()), anyString(), anyString(), anyString()))
                .thenReturn(new PrResult(prUrl, 42));
        when(git.runGitWithOutput(anyList())).thenReturn("saved-sha");
        when(git.runGitWithOutput(List.of("git", "-C", "/tmp/catalog-test", "ls-tree", "--name-only",
                "saved-sha", "--", "flows/catalog-item/1.0"))).thenReturn("");
        var flow = new FlowVersion();
        flow.setFlowId("catalog-item");
        flow.setVersion("1.0");
        var request = PublicationRequest.builder().id(UUID.randomUUID()).status(PublicationStatus.PUBLISHING).build();
        var job = PublicationJob.builder().requestId(request.getId()).build();
        job.setId(UUID.randomUUID());
        job.setEntityType(PublicationEntityType.FLOW);
        job.setEntityId(flow.getFlowId());
        job.setVersion(flow.getVersion());
        var checkout = mock(TemporaryCatalogCheckout.class);
        when(checkout.path()).thenReturn(java.nio.file.Path.of("/tmp/catalog-test"));
        when(git.checkout(anyString(), anyString(), anyString(), anyString())).thenReturn(checkout);
        var flows = mock(WorkflowRepository.class);
        when(flows.findFirstByFlowIdAndVersionOrderBySavedAtDesc(flow.getFlowId(), flow.getVersion())).thenReturn(Optional.of(flow));
        new PublicationPipeline(publications, mock(CatalogYamlWriter.class), git, scm, serviceSettings, resolver,
                operations, tx, mock(SkillRepository.class), mock(SubagentRepository.class), flows).publishFlow(flow, job);
        assertFalse(job.getLogExcerpt().contains(original.getApiToken()));
        assertEquals(prUrl, job.getPrUrl());

        when(settings.findById(SettingsService.CATALOG_REPO_URL_KEY))
                .thenReturn(Optional.of(SystemSetting.builder().settingValue("https://new-scm.example/team/catalog.git").build()));
        when(settings.findById(SettingsService.CATALOG_DEFAULT_BRANCH_KEY))
                .thenReturn(Optional.of(SystemSetting.builder().settingValue("main").build()));
        when(publications.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PUBLISHING)).thenReturn(List.of(request));
        when(publications.findJobsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(job));
        var pr = new PrCoordinates("team", "catalog", 42);
        when(scm.parsePrUrl(prUrl)).thenReturn(pr);
        when(scm.fetchPrState(pr, original.getApiToken(), "gitlab", original.getApiBaseUrl(), original.getUsername()))
                .thenReturn(new PrState(true, true, "merged-sha", job.getBranchName(), "release", "saved-sha"));

        new PublicationPrPollService(publications, resolver, new CatalogPrSettingsAdapter(settings), registry, scm, tx, operations, publicationService).pollPrMergeStatus();

        verify(tx).completePrMerge(request, job, "release", "merged-sha");
        verify(scm, never()).fetchPrState(any(), eq(replacement.getApiToken()), anyString(), anyString(), anyString());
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
                .thenReturn(new PrState(true, true, mergedSha, "fixture/catalog", "release"));
        List<PublicationRequest> requests = List.of(PublicationEntityType.SKILL, PublicationEntityType.SUBAGENT, PublicationEntityType.FLOW)
                .stream().map(type -> PublicationRequest.builder().id(UUID.randomUUID()).entityType(type)
                        .entityId("catalog-item").version("1.0").status(PublicationStatus.PUBLISHING).build()).toList();
        when(publications.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PUBLISHING)).thenReturn(requests);
        for (PublicationRequest request : requests) {
            when(publications.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()))
                    .thenReturn(List.of(PublicationJob.builder().id(UUID.randomUUID()).prUrl(prUrl).prNumber(42)
                            .branchName("fixture/catalog").build()));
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
            when(publications.lockRequest(
                    request.getEntityType(), request.getEntityId(), request.getVersion()))
                    .thenReturn(Optional.of(request));
        }
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(1);

        when(operations.tryAcquire(Kind.POLL)).thenReturn(Optional.of(mock(CatalogOperations.Lease.class)));
        new PublicationPrPollService(publications, resolver, new CatalogPrSettingsAdapter(settings),
                registry, scm,
                new PublicationTxService(publications, skills, subagents, workflows, systemSettings, catalogProvider,
                        catalogPublications, operations), operations, publicationService).pollPrMergeStatus();

        assertEquals(expectedSha, skill.getPublishedCommitSha());
        assertEquals(expectedSha, subagent.getPublishedCommitSha());
        assertEquals(expectedSha, flow.getPublishedCommitSha());
        assertEquals("release", flow.getSourceRef());
        // The CAS UPDATE persists the request status/updatedAt/lastError itself; the in-memory
        // snapshot is deliberately NOT mutated anymore, so we pin the DB-bound transition instead.
        verify(publications, times(requests.size()))
                .transitionIfCurrent(any(), any(), any(), eq(PublicationStatus.PUBLISHED));
    }

    @ParameterizedTest
    @CsvSource({"https://other.example, fixture/catalog", "https://gitlab.example, unrelated"})
    void unverifiableLegacyPrRecordsAnErrorAndKeepsItsReceipt(String receiptOrigin, String remoteBranch) throws Exception {
        var publications = mock(PublicationRepository.class);
        var resolver = mock(CatalogScmProviderResolver.class);
        var scm = mock(ScmPrService.class);
        when(operations.tryAcquire(Kind.POLL)).thenReturn(Optional.of(mock(CatalogOperations.Lease.class)));
        var registry = new ScmApiClientRouter(List.of(new GitlabScmApiClient(ScmProviderTestProperties.create())));
        when(resolver.resolveRequired()).thenReturn(ScmProviderConfig.builder().scmProvider("gitlab")
                .apiBaseUrl("https://gitlab.example").apiToken("secret").username("bot").build());
        var request = PublicationRequest.builder().id(UUID.randomUUID()).entityType(PublicationEntityType.FLOW)
                .entityId("catalog-item").version("1.0").status(PublicationStatus.PUBLISHING).build();
        var job = PublicationJob.builder().id(UUID.randomUUID()).requestId(request.getId()).prNumber(42).branchName("fixture/catalog")
                .prUrl(receiptOrigin + "/team/catalog/-/merge_requests/42").build();
        when(publications.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PUBLISHING)).thenReturn(List.of(request));
        when(publications.findJobsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(job));
        when(publications.lockRequest(PublicationEntityType.FLOW, "catalog-item", "1.0"))
                .thenReturn(Optional.of(request));
        when(publications.transitionIfCurrent(eq(request.getId()), any(), any(), eq(PublicationStatus.PUBLISHING))).thenReturn(1);
        var pr = new PrCoordinates("team", "catalog", 42);
        when(scm.parsePrUrl(job.getPrUrl())).thenReturn(pr);
        when(scm.fetchPrState(pr, "secret", "gitlab", "https://gitlab.example", "bot"))
                .thenReturn(new PrState(true, true, "unverified-sha", remoteBranch, "release"));

        var tx = new PublicationTxService(publications, mock(SkillRepository.class), mock(SubagentRepository.class),
                mock(WorkflowRepository.class), systemSettings, catalogProvider, catalogPublications, operations);
        new PublicationPrPollService(publications, resolver, new CatalogPrSettingsAdapter(mock(SettingsRepository.class)),
                registry, scm, tx, operations, publicationService).pollPrMergeStatus();

        assertEquals(PublicationStatus.PUBLISHING, request.getStatus());
        assertEquals("The saved publication pull request destination could not be verified", request.getLastError());
        verify(publications).saveRequest(request);
        verify(publications, never()).saveJob(any());
        verify(publications, never()).transitionIfCurrent(any(), any(), any(), eq(PublicationStatus.PUBLISHED));
        if ("https://other.example".equals(receiptOrigin)) {
            verify(scm, never()).fetchPrState(any(), anyString(), anyString(), anyString(), anyString());
        }
    }

    @ParameterizedTest
    @CsvSource({"expected, true", "changed, false"})
    void mergedPrChecksSourceCommitIndependentlyOfMergeCommit(String sourceCommit, boolean expectedPublished) throws Exception {
        var publications = mock(PublicationRepository.class);
        var resolver = mock(CatalogScmProviderResolver.class);
        var scm = mock(ScmPrService.class);
        var tx = mock(PublicationTxService.class);
        var provider = ScmProviderConfig.builder().id(UUID.randomUUID()).scmProvider("gitlab")
                .apiBaseUrl("https://gitlab.example").apiToken("secret").build();
        when(resolver.resolveRequired(provider.getId())).thenReturn(provider);
        var registry = new ScmApiClientRouter(List.of(new GitlabScmApiClient(ScmProviderTestProperties.create())));
        var request = PublicationRequest.builder().id(UUID.randomUUID()).status(PublicationStatus.PUBLISHING).build();
        var job = PublicationJob.builder().id(UUID.randomUUID()).requestId(request.getId()).commitSha("expected")
                .branchName("publish/item").prNumber(42).prUrl("https://gitlab.example/team/catalog/-/merge_requests/42")
                .logExcerpt(CatalogPrTarget.record(provider.getId(), "gitlab", provider.getApiBaseUrl(), "main")).build();
        when(publications.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PUBLISHING)).thenReturn(List.of(request));
        when(publications.findJobsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(job));
        var coordinates = new PrCoordinates("team", "catalog", 42);
        when(scm.parsePrUrl(job.getPrUrl())).thenReturn(coordinates);
        when(scm.fetchPrState(coordinates, "secret", "gitlab", provider.getApiBaseUrl(), null))
                .thenReturn(new PrState(true, true, "different-merge-commit", "publish/item", "main", sourceCommit));
        when(operations.tryAcquire(Kind.POLL)).thenReturn(Optional.of(mock(CatalogOperations.Lease.class)));
        new PublicationPrPollService(publications, resolver, new CatalogPrSettingsAdapter(mock(SettingsRepository.class)), registry, scm,
                tx, operations, publicationService).pollPrMergeStatus();
        if (expectedPublished) {
            verify(tx).completePrMerge(request, job, "main", "different-merge-commit");
            verify(tx, never()).failPrMerge(any(), any(), anyString(), anyString());
        } else {
            verify(tx).failPrMerge(eq(request), eq(job), eq(PublicationJob.PR_COMMIT_MISMATCH_STEP), contains(sourceCommit));
            verify(tx, never()).completePrMerge(any(), any(), anyString(), anyString());
        }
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
        when(publications.lockRequest(
                PublicationEntityType.SKILL, "catalog-item", "1.0")).thenReturn(Optional.of(request));
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(1);
        SkillVersion skill = new SkillVersion();
        skill.setSkillId("catalog-item");
        skill.setVersion("1.0");
        when(skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0"))
                .thenReturn(Optional.of(skill));
        doThrow(new IllegalStateException("db down mid-merge"))
                .when(skills).save(any(SkillVersion.class));

        PublicationTxService txService = new PublicationTxService(
                publications, skills, subagents, workflows, systemSettings, catalogProvider, catalogPublications, operations);

        // Must propagate (not be swallowed): the surrounding REQUIRES_NEW rolls BOTH writes
        // back, and the poll iteration logs it and retries the whole CAS transition next time.
        // (In-memory mutation is irrelevant — the loop always re-reads from the database.)
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> txService.completePrMerge(request, receipt(publications, request), "main", "merged-sha"));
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
        when(publications.lockRequest(
                PublicationEntityType.SKILL, "catalog-item", "1.0")).thenReturn(Optional.of(request));
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(0);

        new PublicationTxService(publications, skills, subagents, workflows, systemSettings, catalogProvider, catalogPublications, operations)
                .completePrMerge(request, receipt(publications, request), "main", "merged-sha");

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
        when(publications.lockRequest(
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

        new PublicationTxService(publications, skills, subagents, workflows, systemSettings, catalogProvider, catalogPublications, operations)
                .completePrMerge(request, receipt(publications, request), "main", "merged-sha");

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
        when(publications.lockRequest(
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

        new PublicationTxService(publications, skills, subagents, workflows, systemSettings, catalogProvider, catalogPublications, operations)
                .completePrMerge(request, receipt(publications, request), "main", "merged-sha");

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
        when(publications.lockRequest(
                PublicationEntityType.SKILL, "catalog-item", "1.0")).thenReturn(Optional.of(request));
        when(publications.transitionIfCurrent(any(), any(), any(), any())).thenReturn(1);
        when(publications.findApprovalsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of());
        SkillVersion skill = new SkillVersion();
        skill.setSkillId("catalog-item");
        skill.setVersion("1.0");
        when(skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc("catalog-item", "1.0"))
                .thenReturn(Optional.of(skill));

        new PublicationTxService(publications, skills, subagents, workflows, systemSettings, catalogProvider, catalogPublications, operations)
                .completePrMerge(request, receipt(publications, request), "main", "merged-sha");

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

        when(publications.lockRequest(request.getEntityType(), request.getEntityId(), request.getVersion())).thenReturn(Optional.of(request));
        when(publications.findJobsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(job));
        FlowVersion published = new PublicationTxService(
                publications, skills, subagents, workflows, systemSettings, catalogProvider, catalogPublications, operations)
                .completeFlowPublish(flow, request, job,
                        new CatalogPublicationExecution.PublishResult(null, null, null, "db", false),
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

        when(publications.lockRequest(request.getEntityType(), request.getEntityId(), request.getVersion())).thenReturn(Optional.of(request));
        when(publications.findJobsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(job));
        FlowVersion published = new PublicationTxService(
                publications, skills, subagents, workflows, systemSettings, catalogProvider, catalogPublications, operations)
                .completeFlowPublish(flow, request, job,
                        new CatalogPublicationExecution.PublishResult("sha-1", "https://pr/7", 7, "branch-1", true),
                        "approver-admin");

        org.junit.jupiter.api.Assertions.assertNull(published.getApprovedBy());
        org.junit.jupiter.api.Assertions.assertNull(published.getApprovedAt());
        org.junit.jupiter.api.Assertions.assertEquals(PublicationStatus.PUBLISHING, request.getStatus());
    }
    private PublicationJob receipt(PublicationRepository repository, PublicationRequest request) {
        var receipt = PublicationJob.builder().id(UUID.randomUUID()).requestId(request.getId()).build();
        when(repository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(receipt));
        return receipt;
    }
}
