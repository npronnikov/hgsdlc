package ru.hgd.sdlc.application.publication;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class PublicationServiceTest {

    private PublicationRepository publicationRepository;
    private SkillRepository skillRepository;
    private RuleRepository ruleRepository;
    private WorkflowRepository workflowRepository;
    private PublicationService service;

    @BeforeEach
    void setUp() {
        publicationRepository = Mockito.mock(PublicationRepository.class);
        skillRepository = Mockito.mock(SkillRepository.class);
        ruleRepository = Mockito.mock(RuleRepository.class);
        workflowRepository = Mockito.mock(WorkflowRepository.class);
        PublicationPipeline publicationPipeline = new PublicationPipeline(
                publicationRepository,
                Mockito.mock(CatalogYamlWriter.class),
                Mockito.mock(CatalogGitClient.class),
                Mockito.mock(ScmApiClient.class),
                Mockito.mock(SettingsService.class)
        );
        SkillPublicationStrategy skillStrategy = new SkillPublicationStrategy(
                publicationRepository,
                skillRepository,
                publicationPipeline
        );
        RulePublicationStrategy ruleStrategy = Mockito.mock(RulePublicationStrategy.class);
        FlowPublicationStrategy flowStrategy = Mockito.mock(FlowPublicationStrategy.class);

        service = new PublicationService(publicationRepository, skillStrategy, ruleStrategy, flowStrategy);
    }

    @Test
    void approveSkillPublicationRejectsNonApproverRole() {
        User configurator = userWithRole("alice", Role.FLOW_CONFIGURATOR);
        PublicationRequest request = pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "other-author");
        SkillVersion skill = publishedSkill("skill-a", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-a", "1.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-a", "1.0"))
                .thenReturn(Optional.of(skill));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.approveSkillPublication("skill-a", "1.0", configurator)
        );
        Assertions.assertEquals("Approver role is required", ex.getMessage());
    }

    @Test
    void approveSkillPublicationRejectsSelfApproval() {
        User approver = userWithRole("alice", Role.TECH_APPROVER);
        PublicationRequest request = pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = publishedSkill("skill-a", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-a", "1.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-a", "1.0"))
                .thenReturn(Optional.of(skill));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.approveSkillPublication("skill-a", "1.0", approver)
        );
        Assertions.assertEquals("Self-approval is not allowed", ex.getMessage());
    }

    @Test
    void approveSkillPublicationRejectsNonPendingRequest() {
        User approver = userWithRole("bob", Role.TECH_APPROVER);
        PublicationRequest alreadyApproved = pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "alice");
        alreadyApproved.setStatus(PublicationStatus.APPROVED);
        SkillVersion skill = publishedSkill("skill-a", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-a", "1.0"
        )).thenReturn(Optional.of(alreadyApproved));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-a", "1.0"))
                .thenReturn(Optional.of(skill));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.approveSkillPublication("skill-a", "1.0", approver)
        );
        Assertions.assertEquals("Publication request is not pending approval", ex.getMessage());
    }

    @Test
    void approveSkillPublicationThrowsNotFoundWhenRequestMissing() {
        User approver = userWithRole("bob", Role.TECH_APPROVER);

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "ghost-skill", "1.0"
        )).thenReturn(Optional.empty());

        Assertions.assertThrows(
                NotFoundException.class,
                () -> service.approveSkillPublication("ghost-skill", "1.0", approver)
        );
    }

    @Test
    void rejectSkillPublicationSetsStatusToRejected() {
        User approver = userWithRole("bob", Role.TECH_APPROVER);
        PublicationRequest request = pendingRequest("skill-b", "2.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = publishedSkill("skill-b", "2.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-b", "2.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-b", "2.0"))
                .thenReturn(Optional.of(skill));
        Mockito.when(publicationRepository.saveRequest(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(publicationRepository.saveApproval(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(skillRepository.save(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        service.rejectSkillPublication("skill-b", "2.0", approver, "Not ready yet");

        Assertions.assertEquals(PublicationStatus.REJECTED, request.getStatus());
        Assertions.assertEquals("Not ready yet", request.getLastError());
        Assertions.assertEquals(PublicationStatus.REJECTED, skill.getPublicationStatus());
    }

    @Test
    void retrySkillPublicationRejectsNonFailedRequest() {
        User approver = userWithRole("bob", Role.TECH_APPROVER);
        PublicationRequest pendingRequest = pendingRequest("skill-c", "1.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = publishedSkill("skill-c", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-c", "1.0"
        )).thenReturn(Optional.of(pendingRequest));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-c", "1.0"))
                .thenReturn(Optional.of(skill));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.retrySkillPublication("skill-c", "1.0", approver)
        );
        Assertions.assertEquals("Retry is allowed only for failed or approved requests", ex.getMessage());
    }

    @Test
    void upsertSkillRequestCreatesNewRequestWhenNoneExists() {
        SkillVersion skill = publishedSkill("skill-new", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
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

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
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

        List<PublicationRequest> result = service.listRequests(null);

        Assertions.assertEquals(1, result.size());
        Mockito.verify(publicationRepository).findAllRequestsByOrderByCreatedAtDesc();
        Mockito.verify(publicationRepository, Mockito.never()).findRequestsByStatusOrderByCreatedAtDesc(Mockito.any());
    }

    @Test
    void retrySkillPublicationSucceedsForFailedRequest() {
        User approver = userWithRole("bob", Role.TECH_APPROVER);
        PublicationRequest failedRequest = pendingRequest("skill-retry", "1.0", PublicationEntityType.SKILL, "alice");
        failedRequest.setStatus(PublicationStatus.FAILED);
        SkillVersion skill = teamScopeSkill("skill-retry", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-retry", "1.0"
        )).thenReturn(Optional.of(failedRequest));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-retry", "1.0"))
                .thenReturn(Optional.of(skill));
        Mockito.when(publicationRepository.saveRequest(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(Mockito.any()))
                .thenReturn(List.of());
        Mockito.when(skillRepository.save(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        service.retrySkillPublication("skill-retry", "1.0", approver);

        Assertions.assertEquals(PublicationStatus.PUBLISHED, failedRequest.getStatus());
        Assertions.assertEquals(PublicationStatus.PUBLISHED, skill.getPublicationStatus());
    }

    @Test
    void approveSkillPublicationTeamScopeSetsPublished() {
        User approver = userWithRole("bob", Role.TECH_APPROVER);
        PublicationRequest request = pendingRequest("skill-team", "1.0", PublicationEntityType.SKILL, "alice");
        SkillVersion skill = teamScopeSkill("skill-team", "1.0");

        Mockito.when(publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(
                PublicationEntityType.SKILL, "skill-team", "1.0"
        )).thenReturn(Optional.of(request));
        Mockito.when(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc("skill-team", "1.0"))
                .thenReturn(Optional.of(skill));
        Mockito.when(publicationRepository.saveRequest(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(publicationRepository.saveApproval(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(Mockito.any()))
                .thenReturn(List.of());
        Mockito.when(skillRepository.save(Mockito.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        SkillVersion result = service.approveSkillPublication("skill-team", "1.0", approver);

        Assertions.assertEquals(PublicationStatus.PUBLISHED, request.getStatus());
        Assertions.assertEquals(PublicationStatus.PUBLISHED, result.getPublicationStatus());
        Mockito.verify(publicationRepository, Mockito.never()).saveJob(
                Mockito.argThat(job -> job != null && "git_prepare".equals(((PublicationJob) job).getStep()))
        );
    }

    @Test
    void listRequestsFiltersByStatusWhenProvided() {
        List<PublicationRequest> pending = List.of(
                pendingRequest("skill-a", "1.0", PublicationEntityType.SKILL, "alice")
        );
        Mockito.when(publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PENDING_APPROVAL))
                .thenReturn(pending);

        List<PublicationRequest> result = service.listRequests("PENDING_APPROVAL");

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
}
