package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationApprovalJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationJobJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationRequestJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationRequestPersistenceEntity;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@AutoConfigureMockMvc
class PublicationApprovalPersistenceTest extends RuntimeIntegrationTestBase {

    @Autowired
    private PublicationService publicationService;

    @Autowired
    private SkillRepository skillJpaRepository;

    @Autowired
    private PublicationRequestJpaRepository publicationRequestJpaRepository;

    @Autowired
    private PublicationApprovalJpaRepository publicationApprovalJpaRepository;

    @Autowired
    private PublicationJobJpaRepository publicationJobJpaRepository;

    @BeforeEach
    void setUpTestData() {
        resetRuntimeData();
        UUID catalogProviderId = scmProviderConfigService.create(
                "Publication Approval Provider",
                "github",
                "https://api.github.com",
                "Runtime Test",
                ""
        ).id();
        settingsService.updateWorkspaceRoot(tempDir.toAbsolutePath().toString(), "test");
        settingsService.updateRuntimeCodingAgent("codex", "test");
        settingsService.updateAiTimeoutSeconds(60, "test");
        settingsService.updateCatalogSettings(
                "https://example.com/catalog.git",
                "main",
                true,
                "pr",
                "",
                "",
                "",
                "",
                "",
                catalogProviderId,
                "Runtime Test",
                "runtime-test@example.com",
                "test"
        );
    }

    @Test
    void approveOrgScopeSkillPreservesApprovalWhenPublishFails() {
        SkillVersion skill = skillJpaRepository.save(orgScopeSkill("skill-org", "1.0"));
        PublicationRequest request = publicationRequestJpaRepository.save(PublicationRequestPersistenceEntity.fromDomain(pendingRequest(skill.getSkillId(), skill.getVersion(), "alice"))).toDomain();
        User approver = approver("bob");

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> publicationService.approveSkillPublication(skill.getSkillId(), skill.getVersion(), approver)
        );

        Assertions.assertEquals("Publish failed: scm_api_token is required for PR mode", ex.getMessage());

        PublicationRequest persistedRequest = publicationRequestJpaRepository
                .findByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion())
                .map(PublicationRequestPersistenceEntity::toDomain).orElseThrow();
        SkillVersion persistedSkill = skillJpaRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skill.getSkillId(), skill.getVersion())
                .orElseThrow();

        Assertions.assertEquals(1, persistedRequest.getApprovalCount());
        Assertions.assertEquals(PublicationStatus.FAILED, persistedRequest.getStatus());
        Assertions.assertTrue(persistedRequest.getLastError().contains("scm_api_token"));
        Assertions.assertEquals(1, publicationApprovalJpaRepository.findByRequestIdOrderByCreatedAtDesc(request.getId()).size());
        Assertions.assertEquals(1, publicationJobJpaRepository.findByRequestIdOrderByCreatedAtDesc(request.getId()).size());
        Assertions.assertEquals(PublicationStatus.FAILED, persistedSkill.getPublicationStatus());
        Assertions.assertTrue(persistedSkill.getLastPublishError().contains("scm_api_token"));
    }

    private User approver(String username) {
        return User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .passwordHash("hash")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    private PublicationRequest pendingRequest(String skillId, String version, String author) {
        Instant now = Instant.now();
        return PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.SKILL)
                .entityId(skillId)
                .version(version)
                .canonicalName(skillId + "@" + version)
                .author(author)
                .status(PublicationStatus.PENDING_APPROVAL)
                .approvalCount(0)
                .requiredApprovals(1)
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private SkillVersion orgScopeSkill(String skillId, String version) {
        Instant now = Instant.now();
        return SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId(skillId)
                .version(version)
                .canonicalName(skillId + "@" + version)
                .status(SkillStatus.PUBLISHED)
                .name("Skill " + skillId)
                .description("integration test skill")
                .codingAgent(SkillProvider.CODEX)
                .skillMarkdown("# skill")
                .checksum(null)
                .teamCode("qa")
                .platformCode("BACK")
                .tags(List.of("test"))
                .skillKind("analysis")
                .scope("organization")
                .approvalStatus(SkillApprovalStatus.PENDING_APPROVAL)
                .lifecycleStatus(SkillLifecycleStatus.ACTIVE)
                .publicationStatus(PublicationStatus.PENDING_APPROVAL)
                .savedBy("alice")
                .savedAt(now)
                .build();
    }
}
