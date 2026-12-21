package ru.hgd.sdlc.application.publication;

import ru.hgd.sdlc.application.publication.port.out.CatalogPublicationExecution;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService.CallScope;
import ru.hgd.sdlc.application.settings.CatalogOperations;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.port.out.CatalogPublicationStateStore;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class PublicationServiceTest {

    private PublicationRepository publicationRepository;
    private SkillRepository skillRepository;
    private SubagentRepository subagentRepository;
    private WorkflowRepository workflowRepository;
    private RuntimeSettingsAssembler settingsService;
    private CatalogScmProviderResolver catalogScmProviderResolver;
    private PublicationTxService publicationTxService;
    private PublicationRequestService publicationRequests;
    private DirectFlowPublicationService directFlowPublication;
    private FlowYamlParser flowYamlParser;
    private McpFlowReferenceValidator mcpFlowReferenceValidator;
    private PublicationService service;
    private CatalogOperations operations;

    @BeforeEach
    void setUp() {
        publicationRepository = Mockito.mock(PublicationRepository.class);
        skillRepository = Mockito.mock(SkillRepository.class);
        subagentRepository = Mockito.mock(SubagentRepository.class);
        workflowRepository = Mockito.mock(WorkflowRepository.class);
        settingsService = Mockito.mock(RuntimeSettingsAssembler.class);
        catalogScmProviderResolver = Mockito.mock(CatalogScmProviderResolver.class);
        publicationTxService = Mockito.mock(PublicationTxService.class);
        publicationRequests = new PublicationRequestService(publicationRepository, Mockito.mock(CatalogPublicationStateStore.class));
        flowYamlParser = Mockito.mock(FlowYamlParser.class);
        directFlowPublication = new DirectFlowPublicationService(publicationRepository, workflowRepository, flowYamlParser);
        mcpFlowReferenceValidator = Mockito.mock(McpFlowReferenceValidator.class);
        operations = Mockito.mock(CatalogOperations.class);
        var lease = Mockito.mock(CatalogOperations.Lease.class);
        Mockito.when(operations.tryAcquire(Kind.PUBLISH)).thenReturn(Optional.of(lease));
        PublicationPipeline publicationPipeline = new PublicationPipeline(
                publicationRepository,
                Mockito.mock(CatalogYamlWriter.class),
                Mockito.mock(CatalogGitClient.class),
                Mockito.mock(ScmPrService.class),
                settingsService,
                catalogScmProviderResolver, operations, publicationTxService, skillRepository, subagentRepository, workflowRepository
        );
        service = new PublicationService(
                publicationRepository,
                skillRepository,
                subagentRepository,
                workflowRepository,
                flowYamlParser,
                mcpFlowReferenceValidator,
                Optional.of(publicationPipeline),
                publicationTxService,
                publicationRequests,
                directFlowPublication,
                operations
        );
    }

    @Test
    void organizationApprovalWithoutOwnerDoesNotChangeTheRequest() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);
        PublicationRequest request = pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = publishedSkill("skill-a", "1.0");
        skill.setScope("organization");
        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-a", "1.0")).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-a", "1.0"))
                .thenReturn(Optional.of(skill));
        Mockito.when(operations.tryAcquire(Kind.PUBLISH)).thenReturn(Optional.empty());

        Assertions.assertThrows(ConflictException.class,
                () -> service.approveSkillPublication("skill-a", "1.0", approver));
        Assertions.assertEquals(PublicationStatus.PENDING_APPROVAL, request.getStatus());
        Mockito.verifyNoInteractions(publicationTxService);
    }

    @Test
    void approveSkillPublicationRejectsNonApproverRole() {
        User configurator = userWithRole("alice", Role.PRODUCT_OWNER);
        PublicationRequest request = pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "other-author");
        SkillVersion skill = publishedSkill("skill-a", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-a", "1.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-a", "1.0"))
                .thenReturn(Optional.of(skill));
        Mockito.when(publicationTxService.approveRequest(request, configurator))
                .thenThrow(new ValidationException("Approver role is required"));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.approveSkillPublication("skill-a", "1.0", configurator)
        );
        Assertions.assertEquals("Approver role is required", ex.getMessage());
    }

    @Test
    void approveSkillPublicationRejectsSelfApproval() {
        User approver = userWithRole("alice", Role.FLOW_CONFIGURATOR);
        PublicationRequest request = pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = publishedSkill("skill-a", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-a", "1.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-a", "1.0"))
                .thenReturn(Optional.of(skill));
        Mockito.when(publicationTxService.approveRequest(request, approver))
                .thenThrow(new ValidationException("Self-approval is not allowed"));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.approveSkillPublication("skill-a", "1.0", approver)
        );
        Assertions.assertEquals("Self-approval is not allowed", ex.getMessage());
    }

    @Test
    void approveSkillPublicationRejectsNonPendingRequest() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);
        PublicationRequest alreadyApproved = pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "alice");
        alreadyApproved.setStatus(PublicationStatus.APPROVED);
        SkillVersion skill = publishedSkill("skill-a", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-a", "1.0"
        )).thenReturn(Optional.of(alreadyApproved));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-a", "1.0"))
                .thenReturn(Optional.of(skill));
        Mockito.when(publicationTxService.approveRequest(alreadyApproved, approver))
                .thenThrow(new ValidationException("Publication request is not pending approval"));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.approveSkillPublication("skill-a", "1.0", approver)
        );
        Assertions.assertEquals("Publication request is not pending approval", ex.getMessage());
    }

    @Test
    void directFlowPublicationStoresChecksumForOwnedLaunch() throws Exception {
        FlowVersion flow = teamScopeFlow("direct-flow", "1.0");
        var pipeline = Mockito.mock(PublicationPipeline.class);
        var directService = new PublicationService(publicationRepository, skillRepository, subagentRepository,
                workflowRepository, flowYamlParser, mcpFlowReferenceValidator, Optional.of(pipeline), publicationTxService, publicationRequests, directFlowPublication, operations);
        Mockito.when(flowYamlParser.parse(flow.getFlowYaml()))
                .thenReturn(FlowModel.builder().id("direct-flow").nodes(List.of()).build());
        Mockito.when(mcpFlowReferenceValidator.validate(Mockito.any())).thenReturn(List.of());
        Mockito.when(pipeline.publishFlow(Mockito.eq(flow), Mockito.any()))
                .thenReturn(new CatalogPublicationExecution.PublishResult("commit", null, null, "main", false));
        Mockito.when(workflowRepository.save(flow)).thenReturn(flow);

        FlowVersion published = directService.directPublishFlow(flow, "operator");

        Assertions.assertEquals(FlowStatus.PUBLISHED, published.getStatus());
        Assertions.assertEquals("sha256:" + ChecksumUtil.sha256(published.getFlowYaml()), published.getChecksum());
    }

    @Test
    void approveFlowPublicationTeamScopeStampsApproverViaCompleteFlowPublish() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);
        PublicationRequest request = pendingRequest("flow-team", "1.0", PublicationEntityType.FLOW, "alice");
        FlowVersion flow = teamScopeFlow("flow-team", "1.0");
        Mockito.when(flowYamlParser.parse(flow.getFlowYaml()))
                .thenReturn(FlowModel.builder().id("flow-team").nodes(List.of()).build());
        Mockito.when(mcpFlowReferenceValidator.validate(Mockito.any())).thenReturn(List.of());
        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.FLOW, "flow-team", "1.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(workflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc("flow-team", "1.0"))
                .thenReturn(Optional.of(flow));
        stubApprovedRequest(request, approver.getUsername());
        PublicationJob job = runningFlowJob(request.getId(), "flow-team", "1.0");
        stubStartedFlowPublish(flow, request, approver.getUsername(), job);
        stubCompletedFlowPublish(flow, request, approver.getUsername(), job);

        FlowVersion result = service.approveFlowPublication("flow-team", "1.0", approver);

        Assertions.assertEquals(PublicationStatus.PUBLISHED, request.getStatus());
        Assertions.assertEquals(PublicationStatus.PUBLISHED, result.getPublicationStatus());
        Assertions.assertEquals(FlowStatus.PUBLISHED, result.getStatus());
        Assertions.assertEquals("bob", result.getApprovedBy(),
                "the flow branch must forward the approving actor into completeFlowPublish");
    }

    @Test
    void approveSkillPublicationThrowsNotFoundWhenRequestMissing() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "ghost-skill", "1.0"
        )).thenReturn(Optional.empty());

        Assertions.assertThrows(
                NotFoundException.class,
                () -> service.approveSkillPublication("ghost-skill", "1.0", approver)
        );
    }

    @Test
    void approveSkillPublicationOrgScopePreservesApprovalWhenPublishFails() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);
        PublicationRequest request = pendingRequest("skill-org", "1.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = orgScopeSkill("skill-org", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-org", "1.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-org", "1.0"))
                .thenReturn(Optional.of(skill));
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettingsWithoutScmToken());
        Mockito.when(catalogScmProviderResolver.resolveRequired()).thenReturn(scmProviderWithoutToken());
        stubApprovedRequest(request, approver.getUsername());
        PublicationJob job = runningJob(request.getId(), "skill-org", "1.0");
        stubStartedSkillPublish(skill, request, approver.getUsername(), job);
        stubFailedSkillPublish(skill, request, job);

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.approveSkillPublication("skill-org", "1.0", approver)
        );

        Assertions.assertEquals("Publish failed: scm_api_token is required for PR mode", ex.getMessage());
        Assertions.assertEquals(1, request.getApprovalCount());
        Assertions.assertEquals(PublicationStatus.FAILED, request.getStatus());
        Assertions.assertTrue(request.getLastError().contains("scm_api_token"));
        Assertions.assertEquals(PublicationStatus.FAILED, skill.getPublicationStatus());
    }

    @Test
    void rejectSkillPublicationSetsStatusToRejected() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);
        PublicationRequest request = pendingRequest("skill-b", "2.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = publishedSkill("skill-b", "2.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-b", "2.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-b", "2.0"))
                .thenReturn(Optional.of(skill));
        Mockito.when(publicationRepository.transitionIfCurrent(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(1);
        Mockito.when(publicationRepository.saveRequest(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(publicationRepository.saveApproval(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(skillRepository.save(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        service.rejectSkillPublication("skill-b", "2.0", approver, "Not ready yet");

        // Отказ переводит заявку CAS-ом, гарантированно из PENDING_APPROVAL.
        Mockito.verify(publicationRepository).transitionIfCurrent(
                Mockito.eq(request.getId()), Mockito.any(),
                Mockito.eq(List.of(PublicationStatus.PENDING_APPROVAL)),
                Mockito.eq(PublicationStatus.REJECTED));
        Assertions.assertEquals(PublicationStatus.REJECTED, request.getStatus());
        Assertions.assertEquals("Not ready yet", request.getLastError());
        Assertions.assertEquals(PublicationStatus.REJECTED, skill.getPublicationStatus());
    }

    @Test
    void rejectSkillPublicationLosingRaceWithWithdrawConflicts() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);
        PublicationRequest request = pendingRequest("skill-c", "2.0", PublicationEntityType.SKILL, "alice");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-c", "2.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-c", "2.0"))
                .thenReturn(Optional.of(publishedSkill("skill-c", "2.0")));
        // Автор успел отозвать заявку — CAS не находит PENDING_APPROVAL.
        Mockito.when(publicationRepository.transitionIfCurrent(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(0);

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.rejectSkillPublication("skill-c", "2.0", approver, "Not ready yet"));
        // Без CAS слепой save вернул бы отозванную заявку в очередь как REJECTED.
        Mockito.verify(publicationRepository, Mockito.never()).saveRequest(Mockito.any());
        Mockito.verify(skillRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void retrySkillPublicationRejectsNonFailedRequest() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);
        PublicationRequest pendingRequest = pendingRequest("skill-c", "1.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = publishedSkill("skill-c", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-c", "1.0"
        )).thenReturn(Optional.of(pendingRequest));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-c", "1.0"))
                .thenReturn(Optional.of(skill));
        Mockito.doThrow(new ValidationException("Retry is allowed only for failed or approved requests"))
                .when(publicationTxService).retryRequest(pendingRequest);

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.retrySkillPublication("skill-c", "1.0", approver)
        );
        Assertions.assertEquals("Retry is allowed only for failed or approved requests", ex.getMessage());
    }

    @Test
    void upsertSkillRequestCreatesNewRequestWhenNoneExists() {
        SkillVersion skill = publishedSkill("skill-new", "1.0");

        Mockito.when(publicationRepository.lockRequest(
                PublicationEntityType.SKILL, "skill-new", "1.0"
        )).thenReturn(Optional.empty());
        Mockito.when(publicationRepository.saveRequest(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        service.upsertSkillRequest(skill, "actor-x");

        Mockito.verify(publicationRepository).saveRequest(Mockito.argThat(req ->
                req.getEntityId().equals("skill-new")
                && req.getVersion().equals("1.0")
                && req.getStatus() == PublicationStatus.PENDING_APPROVAL
                && "actor-x".equals(req.getAuthor())
        ));
    }

    @Test
    void upsertSkillRequestUpdatesExistingRequest() {
        SkillVersion skill = publishedSkill("skill-existing", "1.0");
        PublicationRequest existing = PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.SKILL)
                .entityId("skill-existing")
                .version("1.0")
                .canonicalName("skill-existing@1.0")
                .author("original-actor")
                .status(PublicationStatus.REJECTED)
                .approvalCount(0)
                .requiredApprovals(1)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        Mockito.when(publicationRepository.lockRequest(
                PublicationEntityType.SKILL, "skill-existing", "1.0"
        )).thenReturn(Optional.of(existing));
        Mockito.when(publicationRepository.saveRequest(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        service.upsertSkillRequest(skill, "re-submitter");

        Assertions.assertEquals(PublicationStatus.PENDING_APPROVAL, existing.getStatus());
        Mockito.verify(publicationRepository).saveRequest(existing);
    }

    @Test
    void listRequestsReturnsAllWhenStatusIsNull() {
        List<PublicationRequest> all = List.of(
                pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "alice")
        );
        Mockito.when(publicationRepository.findAllRequestsByOrderByCreatedAtDesc()).thenReturn(all);

        List<PublicationRequest> result = new PublicationQueryService(publicationRepository).listRequests(null);

        Assertions.assertEquals(1, result.size());
        Mockito.verify(publicationRepository).findAllRequestsByOrderByCreatedAtDesc();
        Mockito.verify(publicationRepository, Mockito.never()).findRequestsByStatusOrderByCreatedAtDesc(Mockito.any());
    }

    @Test
    void retrySkillPublicationSucceedsForFailedRequest() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);
        PublicationRequest failedRequest = pendingRequest("skill-retry", "1.0", PublicationEntityType.SKILL, "alice");
        failedRequest.setStatus(PublicationStatus.FAILED);
        SkillVersion skill = teamScopeSkill("skill-retry", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-retry", "1.0"
        )).thenReturn(Optional.of(failedRequest));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-retry", "1.0"))
                .thenReturn(Optional.of(skill));
        stubRetriedRequest(failedRequest);
        PublicationJob job = runningJob(failedRequest.getId(), "skill-retry", "1.0");
        stubStartedSkillPublish(skill, failedRequest, approver.getUsername(), job);
        stubCompletedSkillPublish(skill, failedRequest, job);

        service.retrySkillPublication("skill-retry", "1.0", approver);

        Assertions.assertEquals(PublicationStatus.PUBLISHED, failedRequest.getStatus());
        Assertions.assertEquals(PublicationStatus.PUBLISHED, skill.getPublicationStatus());
    }

    @ParameterizedTest
    @EnumSource(value = PublicationStatus.class, names = {"PENDING_APPROVAL", "REJECTED"})
    void retryOfAResetCatalogRequestOnlyRecoversItsExistingPr(PublicationStatus resetStatus) throws Exception {
        String catalog = "https://example.test/team/catalog.git";
        String endpoint = "https://example.test/api";
        String prUrl = "https://example.test/team/catalog/pull/42";
        var provider = ScmProviderConfig.builder().id(UUID.randomUUID()).scmProvider("github").apiBaseUrl(endpoint)
                .username("catalog-bot").apiToken("test-token").build();
        var runtime = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(runtime.catalogRepoUrl()).thenReturn(catalog);
        Mockito.when(runtime.catalogDefaultBranch()).thenReturn("main");
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtime);
        Mockito.when(catalogScmProviderResolver.resolveRequired()).thenReturn(provider);

        var request = pendingRequest("catalog-item", "1.0", PublicationEntityType.SKILL, "alice");
        request.setStatus(resetStatus);
        var skill = orgScopeSkill(request.getEntityId(), request.getVersion());
        var attempt = PublicationJob.builder().id(UUID.randomUUID()).requestId(request.getId())
                .status(PublicationJobStatus.FAILED).step("create_pr").branchName("publish/skill/catalog-item").commitSha("saved-sha")
                .logExcerpt("catalog-destination-v1:" + ChecksumUtil.sha256(String.join("\n", catalog, "main", "github", endpoint)))
                .build();
        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                request.getEntityType(), request.getEntityId(), request.getVersion())).thenReturn(Optional.of(request));
        Mockito.when(publicationRepository.lockRequest(request.getEntityType(), request.getEntityId(), request.getVersion()))
                .thenReturn(Optional.of(request));
        Mockito.when(publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(attempt));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(skill.getSkillId(), skill.getVersion()))
                .thenReturn(Optional.of(skill));
        Mockito.when(skillRepository.save(skill)).thenReturn(skill);
        var git = Mockito.mock(CatalogGitClient.class);

        var scm = Mockito.mock(ScmPrService.class);
        Mockito.when(scm.findExistingPullRequest(catalog, "main", "github", endpoint, provider.getApiToken(),
                        provider.getUsername(), attempt.getBranchName()))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(new PrResult(prUrl, 42)));
        var prCoordinates = new ru.hgd.sdlc.application.publication.port.out.PrCoordinates("team", "catalog", 42);
        Mockito.when(scm.parsePrUrl(prUrl)).thenReturn(prCoordinates);
        Mockito.when(scm.fetchPrState(prCoordinates, provider.getApiToken(), "github", endpoint, provider.getUsername()))
                .thenReturn(new ru.hgd.sdlc.application.publication.port.out.PrState(false, false, null, attempt.getBranchName(), "main", "saved-sha"));
        var tx = new PublicationTxService(publicationRepository, skillRepository, subagentRepository, workflowRepository,
                Mockito.mock(SystemSettingStore.class), catalogScmProviderResolver, Mockito.mock(CatalogPublicationStateStore.class), operations);
        var pipeline = new PublicationPipeline(publicationRepository, Mockito.mock(CatalogYamlWriter.class), git,
                scm, settingsService, catalogScmProviderResolver, operations, tx, skillRepository, subagentRepository, workflowRepository);
        var retry = new PublicationService(publicationRepository, skillRepository, subagentRepository, workflowRepository,
                flowYamlParser, mcpFlowReferenceValidator, Optional.of(pipeline), tx, publicationRequests, directFlowPublication, operations);
        var approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);

        Assertions.assertThrows(ConflictException.class,
                () -> retry.retrySkillPublication(skill.getSkillId(), skill.getVersion(), approver));
        Assertions.assertEquals(PublicationStatus.FAILED, request.getStatus());
        Assertions.assertNull(attempt.getPrUrl());

        var updated = retry.retrySkillPublication(skill.getSkillId(), skill.getVersion(), approver);

        Assertions.assertEquals(PublicationStatus.PUBLISHING, request.getStatus());
        Assertions.assertEquals(prUrl, updated.getPublishedPrUrl());
        Assertions.assertEquals(prUrl, attempt.getPrUrl());
        Mockito.verify(publicationRepository, Mockito.atLeastOnce()).saveJob(attempt);
        Mockito.verifyNoInteractions(git);
        Mockito.verify(scm, Mockito.times(2)).findExistingPullRequest(catalog, "main", "github", endpoint, provider.getApiToken(),
                provider.getUsername(), attempt.getBranchName());

    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void retryAfterFailedPushRequiresUnchangedDestinationAfterRemoteBranchVerification(boolean destinationChanged)
            throws Exception {
        String oldRepository = "https://example.test/team/catalog.git";
        String replacement = "https://example.test/team/replacement.git";
        String endpoint = "https://example.test/api";
        var provider = ScmProviderConfig.builder().id(UUID.randomUUID()).name("Catalog SCM").scmProvider("github")
                .apiBaseUrl(endpoint).username("catalog-bot").apiToken("test-token").build();
        var request = pendingRequest("catalog-item", "1.0", PublicationEntityType.SKILL, "test");
        request.setStatus(PublicationStatus.FAILED);
        var job = PublicationJob.builder().id(UUID.randomUUID()).requestId(request.getId()).entityType(request.getEntityType())
                .entityId(request.getEntityId()).version(request.getVersion()).status(PublicationJobStatus.FAILED).step("push_branch")
                .branchName("publish/skill/catalog-item").commitSha("saved-sha").build();
        Mockito.when(publicationRepository.lockRequest(request.getEntityType(), request.getEntityId(), request.getVersion()))
                .thenReturn(Optional.of(request));
        Mockito.when(publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId())).thenReturn(List.of(job));
        job.setLogExcerpt("catalog-destination-v1:" + ChecksumUtil.sha256(String.join("\n", oldRepository, "main", "github", endpoint))
                + "\n" + CatalogPrTarget.record(provider.getId(), "github", endpoint, "main"));
        var runtime = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(runtime.catalogRepoUrl()).thenReturn(oldRepository);
        Mockito.when(runtime.catalogDefaultBranch()).thenReturn("main");
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtime);
        Mockito.when(catalogScmProviderResolver.resolveRequired()).thenReturn(provider);
        var storedSettings = Mockito.mock(SystemSettingStore.class);
        Mockito.when(storedSettings.getCatalogDefaultBranch()).thenReturn("main");
        Mockito.when(storedSettings.getCatalogRepoUrl()).thenReturn(oldRepository);
        var git = Mockito.mock(CatalogGitClient.class);
        Mockito.when(git.remoteBranchCommit(oldRepository, provider.getUsername(), provider.getApiToken(),
                        job.getBranchName()))
                .thenAnswer(call -> {
                    if (destinationChanged) {
                        Mockito.when(storedSettings.getCatalogRepoUrl()).thenReturn(replacement);
                    }
                    return Optional.of(job.getCommitSha());
                });
        var scm = Mockito.mock(ScmPrService.class);
        Mockito.when(scm.createOrFindPullRequest(Mockito.any(CallScope.class), Mockito.anyString(), Mockito.anyString(),
                        Mockito.anyString(), Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                        Mockito.anyString(), Mockito.anyString(), Mockito.anyString()))
                .thenReturn(new PrResult("https://example.test/team/catalog/pull/42", 42));
        var tx = new PublicationTxService(publicationRepository, skillRepository, subagentRepository, workflowRepository,
                storedSettings, catalogScmProviderResolver, Mockito.mock(CatalogPublicationStateStore.class), operations);
        var pipeline = new PublicationPipeline(publicationRepository, Mockito.mock(CatalogYamlWriter.class), git,
                scm, settingsService, catalogScmProviderResolver, operations, tx, skillRepository, subagentRepository, workflowRepository);

        if (destinationChanged) {
            Assertions.assertThrows(ConflictException.class, () -> pipeline.reconcile(job, "catalog-item@1.0"));
            Assertions.assertEquals("push_branch", job.getStep());
            Mockito.verifyNoInteractions(scm);
        } else {
            var result = pipeline.reconcile(job, "catalog-item@1.0");
            Assertions.assertEquals("https://example.test/team/catalog/pull/42", result.prUrl());
            Assertions.assertEquals("create_pr", job.getStep());
            var sequence = Mockito.inOrder(storedSettings, publicationRepository, scm);
            sequence.verify(storedSettings).lockCatalogDestination();
            sequence.verify(publicationRepository).saveJob(job);
            // публикация каталога идёт вне запуска, но адресатом в журнале зовётся имя провайдера из настроек
            sequence.verify(scm).createOrFindPullRequest(new CallScope(null, null, "Catalog SCM"), oldRepository, "main",
                    "github", endpoint, provider.getApiToken(), provider.getUsername(), job.getBranchName(),
                    "Publish catalog-item@1.0", "Automated publication from SDLC");
        }
    }

    @Test
    void approveSkillPublicationTeamScopeSetsPublished() {
        User approver = userWithRole("bob", Role.FLOW_CONFIGURATOR);
        PublicationRequest request = pendingRequest("skill-team", "1.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = teamScopeSkill("skill-team", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-team", "1.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-team", "1.0"))
                .thenReturn(Optional.of(skill));
        stubApprovedRequest(request, approver.getUsername());
        PublicationJob job = runningJob(request.getId(), "skill-team", "1.0");
        stubStartedSkillPublish(skill, request, approver.getUsername(), job);
        stubCompletedSkillPublish(skill, request, job);

        SkillVersion result = service.approveSkillPublication("skill-team", "1.0", approver);

        Assertions.assertEquals(PublicationStatus.PUBLISHED, request.getStatus());
        Assertions.assertEquals(PublicationStatus.PUBLISHED, result.getPublicationStatus());
        Mockito.verify(publicationRepository, Mockito.never()).saveJob(
                Mockito.argThat(savedJob -> savedJob != null && "git_prepare".equals(((PublicationJob) savedJob).getStep()))
        );
    }

    @Test
    void listRequestsFiltersByStatusWhenProvided() {
        List<PublicationRequest> pending = List.of(
                pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "alice")
        );
        Mockito.when(publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PENDING_APPROVAL))
                .thenReturn(pending);

        List<PublicationRequest> result = new PublicationQueryService(publicationRepository).listRequests("PENDING_APPROVAL");

        Assertions.assertEquals(1, result.size());
        Mockito.verify(publicationRepository).findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PENDING_APPROVAL);
    }

    private User userWithRole(String username, Role role) {
        return User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .role(role)
                .roles(Set.of(role))
                .passwordHash("hash")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    private FlowVersion flowWithMissingMcp() {
        return FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("flow-a")
                .version("1.0")
                .canonicalName("flow-a@1.0")
                .scope("team")
                .status(FlowStatus.DRAFT)
                .flowYaml("id: flow-a\n")
                .savedAt(Instant.now())
                .savedBy("alice")
                .build();
    }

    private void stubMissingMcpValidation(FlowVersion flow) {
        FlowModel model = FlowModel.builder()
                .id(flow.getFlowId())
                .nodes(List.of(NodeModel.builder()
                        .id("implement")
                        .type("ai")
                        .mcpRefs(List.of("github"))
                        .build()))
                .build();
        Mockito.when(flowYamlParser.parse(flow.getFlowYaml())).thenReturn(model);
        Mockito.when(mcpFlowReferenceValidator.validate(model))
                .thenReturn(List.of("Referenced MCP servers not found: github"));
    }

    private PublicationRequest pendingRequest(String entityId, String version,
                                              PublicationEntityType entityType, String author) {
        Instant now = Instant.now();
        return PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(entityType)
                .entityId(entityId)
                .version(version)
                .canonicalName(entityId + "@" + version)
                .author(author)
                .status(PublicationStatus.PENDING_APPROVAL)
                .approvalCount(0)
                .requiredApprovals(1)
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private void stubApprovedRequest(PublicationRequest request, String approverId) {
        Mockito.when(publicationTxService.approveRequest(Mockito.same(request), Mockito.any(User.class)))
                .thenAnswer(invocation -> {
                    request.setStatus(PublicationStatus.APPROVED);
                    request.setApprovalCount(request.getApprovalCount() + 1);
                    request.setUpdatedAt(Instant.now());
                    request.setLastError(null);
                    return approverId;
                });
    }

    private void stubRetriedRequest(PublicationRequest request) {
        Mockito.doAnswer(invocation -> {
            request.setStatus(PublicationStatus.APPROVED);
            request.setUpdatedAt(Instant.now());
            request.setLastError(null);
            return null;
        }).when(publicationTxService).retryRequest(request);
    }

    private void stubStartedSkillPublish(
            SkillVersion skill,
            PublicationRequest request,
            String actor,
            PublicationJob job
    ) {
        Mockito.when(publicationTxService.startSkillPublish(skill, request, actor))
                .thenAnswer(invocation -> {
                    skill.setPublicationStatus(PublicationStatus.PUBLISHING);
                    skill.setLastPublishError(null);
                    skill.setSavedAt(Instant.now());
                    skill.setSavedBy(actor);
                    request.setStatus(PublicationStatus.PUBLISHING);
                    request.setUpdatedAt(Instant.now());
                    request.setLastError(null);
                    return job;
                });
    }

    private void stubCompletedSkillPublish(
            SkillVersion skill,
            PublicationRequest request,
            PublicationJob job
    ) {
        Mockito.when(publicationTxService.completeSkillPublish(
                        Mockito.same(skill),
                        Mockito.same(request),
                        Mockito.same(job),
                        Mockito.any(),
                        Mockito.any()
                ))
                .thenAnswer(invocation -> {
                    CatalogPublicationExecution.PublishResult result = invocation.getArgument(3);
                    request.setStatus(result.awaitingMerge() ? PublicationStatus.PUBLISHING : PublicationStatus.PUBLISHED);
                    request.setUpdatedAt(Instant.now());
                    request.setLastError(null);
                    skill.setPublishedCommitSha(result.commitSha());
                    skill.setPublishedPrUrl(result.prUrl());
                    skill.setLastPublishError(null);
                    skill.setSourcePath("skills/" + skill.getSkillId() + "/" + skill.getVersion());
                    skill.setSourceRef(result.sourceRef());
                    if (!result.awaitingMerge()) {
                        skill.setPublicationStatus(PublicationStatus.PUBLISHED);
                        skill.setStatus(SkillStatus.PUBLISHED);
                    }
                    return skill;
                });
    }

    private void stubStartedFlowPublish(
            FlowVersion flow,
            PublicationRequest request,
            String actor,
            PublicationJob job
    ) {
        Mockito.when(publicationTxService.startFlowPublish(flow, request, actor))
                .thenAnswer(invocation -> {
                    flow.setPublicationStatus(PublicationStatus.PUBLISHING);
                    flow.setLastPublishError(null);
                    flow.setSavedAt(Instant.now());
                    flow.setSavedBy(actor);
                    request.setStatus(PublicationStatus.PUBLISHING);
                    request.setUpdatedAt(Instant.now());
                    request.setLastError(null);
                    return job;
                });
    }

    private void stubCompletedFlowPublish(
            FlowVersion flow,
            PublicationRequest request,
            String actor,
            PublicationJob job
    ) {
        Mockito.when(publicationTxService.completeFlowPublish(
                        Mockito.same(flow),
                        Mockito.same(request),
                        Mockito.same(job),
                        Mockito.any(),
                        Mockito.eq(actor)
                ))
                .thenAnswer(invocation -> {
                    CatalogPublicationExecution.PublishResult result = invocation.getArgument(3);
                    request.setStatus(result.awaitingMerge() ? PublicationStatus.PUBLISHING : PublicationStatus.PUBLISHED);
                    request.setUpdatedAt(Instant.now());
                    request.setLastError(null);
                    flow.setPublishedCommitSha(result.commitSha());
                    flow.setLastPublishError(null);
                    if (!result.awaitingMerge()) {
                        flow.setPublicationStatus(PublicationStatus.PUBLISHED);
                        flow.setStatus(FlowStatus.PUBLISHED);
                        if (flow.getApprovedBy() == null) flow.setApprovedBy(actor);
                        if (flow.getApprovedAt() == null) flow.setApprovedAt(Instant.now());
                    }
                    return flow;
                });
    }

    private void stubFailedSkillPublish(
            SkillVersion skill,
            PublicationRequest request,
            PublicationJob job
    ) {
        Mockito.when(publicationTxService.failSkillPublish(
                        Mockito.same(skill),
                        Mockito.same(request),
                        Mockito.same(job),
                        Mockito.anyString()
                ))
                .thenAnswer(invocation -> {
                    String error = invocation.getArgument(3);
                    request.setStatus(PublicationStatus.FAILED);
                    request.setUpdatedAt(Instant.now());
                    request.setLastError(error);
                    skill.setPublicationStatus(PublicationStatus.FAILED);
                    skill.setLastPublishError(error);
                    return skill;
                });
    }

    private PublicationJob runningJob(UUID requestId, String entityId, String version) {
        Instant now = Instant.now();
        return PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(requestId)
                .entityType(PublicationEntityType.SKILL)
                .entityId(entityId)
                .version(version)
                .status(ru.hgd.sdlc.domain.publication.PublicationJobStatus.RUNNING)
                .step("prepare")
                .attemptNo(1)
                .startedAt(now)
                .createdAt(now)
                .build();
    }

    private PublicationJob runningFlowJob(UUID requestId, String entityId, String version) {
        Instant now = Instant.now();
        return PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(requestId)
                .entityType(PublicationEntityType.FLOW)
                .entityId(entityId)
                .version(version)
                .status(ru.hgd.sdlc.domain.publication.PublicationJobStatus.RUNNING)
                .step("prepare")
                .attemptNo(1)
                .startedAt(now)
                .createdAt(now)
                .build();
    }

    private SkillVersion publishedSkill(String skillId, String version) {
        return SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId(skillId)
                .version(version)
                .canonicalName(skillId + "@" + version)
                .status(SkillStatus.PUBLISHED)
                .name(skillId)
                .description("Test skill")
                .publicationStatus(PublicationStatus.PENDING_APPROVAL)
                .savedBy("test")
                .savedAt(Instant.now())
                .build();
    }

    private FlowVersion teamScopeFlow(String flowId, String version) {
        return FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId(flowId)
                .version(version)
                .canonicalName(flowId + "@" + version)
                .scope("team")
                .status(FlowStatus.DRAFT)
                .flowYaml("id: " + flowId + "\n")
                .savedAt(Instant.now())
                .savedBy("alice")
                .build();
    }

    private SkillVersion teamScopeSkill(String skillId, String version) {
        return SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId(skillId)
                .version(version)
                .canonicalName(skillId + "@" + version)
                .status(SkillStatus.PUBLISHED)
                .name(skillId)
                .description("Team scope skill")
                .scope("team")
                .publicationStatus(PublicationStatus.PENDING_APPROVAL)
                .savedBy("test")
                .savedAt(Instant.now())
                .build();
    }

    private SkillVersion orgScopeSkill(String skillId, String version) {
        return SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId(skillId)
                .version(version)
                .canonicalName(skillId + "@" + version)
                .status(SkillStatus.PUBLISHED)
                .name(skillId)
                .description("Org scope skill")
                .scope("organization")
                .publicationStatus(PublicationStatus.PENDING_APPROVAL)
                .savedBy("test")
                .savedAt(Instant.now())
                .build();
    }

    private SettingsService.RuntimeSettings runtimeSettingsWithoutScmToken() {
        return new SettingsService.RuntimeSettings(
                "/tmp/workspace",
                "codex",
                null,
                60,
                4,
                2,
                1,
                3,
                130000,
                180,
                10,
                3,
                10,
                "0 0 * * * *",
                10,
                7,
                7,
                30,
                true,
                false,
                "en",
                null,
                null,
                null,
                false,
                false,
                null,
                "https://example.com/catalog.git",
                "main",
                true,
                "pr",
                null,
                null,
                null,
                null,
                null,
                null,
                "Local User",
                "local@example.com",
                Instant.now(),
                "test"
        );
    }

    private ScmProviderConfig scmProviderWithoutToken() {
        return ScmProviderConfig.builder()
                .id(UUID.randomUUID())
                .name("catalog")
                .scmProvider("github")
                .apiBaseUrl("https://api.github.com")
                .username("catalog-bot")
                .apiToken("")
                .build();
    }
}
