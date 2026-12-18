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
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationApprovalJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationJobJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationRequestJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationRequestPersistenceEntity;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentApprovalStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockMvc coverage for the CATALOG approve endpoints (previously zero — which is why the
 * transaction-audit defect H1 went unnoticed): the endpoint used to mutate the entity in an
 * outer @Transactional before delegating to the publication pipeline, colliding with
 * startSkillPublish's REQUIRES_NEW merge — a deterministic 500 on every call with the
 * request already committed APPROVED and the entity stuck PENDING_APPROVAL. Now the
 * endpoint is a read-only guard + delegation, and these tests pin that request, entity
 * and job stay CONSISTENT on both the happy path and the publish-failure path.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@AutoConfigureMockMvc
class CatalogApproveEndpointTest extends RuntimeIntegrationTestBase {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private SkillRepository skillJpaRepository;

    @Autowired
    private SubagentRepository subagentJpaRepository;

    @Autowired
    private PublicationRequestJpaRepository publicationRequestJpaRepository;

    @Autowired
    private PublicationApprovalJpaRepository publicationApprovalJpaRepository;

    @Autowired
    private PublicationJobJpaRepository publicationJobJpaRepository;

    @BeforeEach
    void setUpTestData() {
        resetRuntimeData();
    }

    @Test
    void skillApproveEndpointPublishesTeamScopeWithConsistentState() throws Exception {
        String token = loginAsAdmin();
        SkillVersion skill = skillJpaRepository.save(skill("skill-approve-t1", "team"));
        PublicationRequest request = publicationRequestJpaRepository
                .save(PublicationRequestPersistenceEntity.fromDomain(pendingRequest(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion()))).toDomain();

        // Before the H1 fix this call was a 500 (ObjectOptimisticLockingFailureException).
        mockMvc.perform(post("/api/skills/{id}/versions/{v}/approve", skill.getSkillId(), skill.getVersion())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        SkillVersion persistedSkill = skillJpaRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skill.getSkillId(), skill.getVersion())
                .orElseThrow();
        PublicationRequest persistedRequest = publicationRequestJpaRepository
                .findByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion())
                .map(PublicationRequestPersistenceEntity::toDomain).orElseThrow();

        Assertions.assertEquals(PublicationStatus.PUBLISHED, persistedRequest.getStatus());
        Assertions.assertEquals(PublicationStatus.PUBLISHED, persistedSkill.getPublicationStatus());
        Assertions.assertEquals(SkillStatus.PUBLISHED, persistedSkill.getStatus());
        Assertions.assertEquals(SkillApprovalStatus.PUBLISHED, persistedSkill.getApprovalStatus());
        Assertions.assertEquals("admin", persistedSkill.getApprovedBy(),
                "approvedBy moved from the (removed) catalog-path mutation into completeSkillPublish");
        Assertions.assertNotNull(persistedSkill.getApprovedAt());
        Assertions.assertEquals(PublicationJobStatus.COMPLETED,
                publicationJobJpaRepository.findByRequestIdOrderByCreatedAtDesc(request.getId()).get(0).getStatus());
        Assertions.assertEquals(1,
                publicationApprovalJpaRepository.findByRequestIdOrderByCreatedAtDesc(request.getId()).size());

        // Second call: the read-only guard answers 400, not a 500 and not a second job.
        mockMvc.perform(post("/api/skills/{id}/versions/{v}/approve", skill.getSkillId(), skill.getVersion())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
        Assertions.assertEquals(1,
                publicationJobJpaRepository.findByRequestIdOrderByCreatedAtDesc(request.getId()).size());
    }

    @Test
    void skillApproveEndpointFailurePathLeavesConsistentStateNotStuck() throws Exception {
        String token = loginAsAdmin();
        // organization scope -> real git pipeline -> deterministic failure (no scm_api_token)
        SkillVersion skill = skillJpaRepository.save(skill("skill-approve-f1", "organization"));
        PublicationRequest request = publicationRequestJpaRepository
                .save(PublicationRequestPersistenceEntity.fromDomain(pendingRequest(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion()))).toDomain();

        mockMvc.perform(post("/api/skills/{id}/versions/{v}/approve", skill.getSkillId(), skill.getVersion())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        SkillVersion persistedSkill = skillJpaRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skill.getSkillId(), skill.getVersion())
                .orElseThrow();
        PublicationRequest persistedRequest = publicationRequestJpaRepository
                .findByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion())
                .map(PublicationRequestPersistenceEntity::toDomain).orElseThrow();

        // The pre-fix wedge was: request APPROVED (committed by approveRequest's REQUIRES_NEW)
        // while the entity stayed PENDING_APPROVAL forever with no job and no UI exit.
        Assertions.assertEquals(PublicationStatus.FAILED, persistedRequest.getStatus());
        Assertions.assertEquals(PublicationStatus.FAILED, persistedSkill.getPublicationStatus());
        Assertions.assertNotNull(persistedSkill.getLastPublishError());
    }

    @Test
    void subagentApproveEndpointPublishesTeamScopeWithConsistentState() throws Exception {
        String token = loginAsAdmin();
        SubagentVersion subagent = subagentJpaRepository.save(subagent("sub-approve-t1"));
        PublicationRequest request = publicationRequestJpaRepository
                .save(PublicationRequestPersistenceEntity.fromDomain(pendingRequest(PublicationEntityType.SUBAGENT, subagent.getSubagentId(), subagent.getVersion()))).toDomain();

        mockMvc.perform(post("/api/subagents/{id}/versions/{v}/approve", subagent.getSubagentId(), subagent.getVersion())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        SubagentVersion persisted = subagentJpaRepository
                .findFirstBySubagentIdAndVersionOrderBySavedAtDesc(subagent.getSubagentId(), subagent.getVersion())
                .orElseThrow();
        Assertions.assertEquals(PublicationStatus.PUBLISHED, persisted.getPublicationStatus());
        Assertions.assertEquals(SubagentStatus.PUBLISHED, persisted.getStatus());
        Assertions.assertEquals(SubagentApprovalStatus.PUBLISHED, persisted.getApprovalStatus());
        Assertions.assertEquals("admin", persisted.getApprovedBy());
        Assertions.assertEquals(PublicationJobStatus.COMPLETED,
                publicationJobJpaRepository.findByRequestIdOrderByCreatedAtDesc(request.getId()).get(0).getStatus());
    }

    // ---- fixtures ----

    private SkillVersion skill(String skillId, String scope) {
        Instant now = Instant.now();
        return SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId(skillId)
                .version("1.0")
                .canonicalName(skillId + "@1.0")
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
                .scope(scope)
                .approvalStatus(SkillApprovalStatus.PENDING_APPROVAL)
                .lifecycleStatus(SkillLifecycleStatus.ACTIVE)
                .publicationStatus(PublicationStatus.PENDING_APPROVAL)
                .savedBy("alice")
                .savedAt(now)
                .build();
    }

    private SubagentVersion subagent(String subagentId) {
        Instant now = Instant.now();
        return SubagentVersion.builder()
                .id(UUID.randomUUID())
                .subagentId(subagentId)
                .version("1.0")
                .canonicalName(subagentId + "@1.0")
                .status(SubagentStatus.PUBLISHED)
                .name("Subagent " + subagentId)
                .description("integration test subagent")
                .codingAgent(SubagentProvider.CODEX)
                .definitionContent("definition")
                .checksum(null)
                .teamCode("qa")
                .platformCode("BACK")
                .tags(List.of("test"))
                .scope("team")
                .approvalStatus(SubagentApprovalStatus.PENDING_APPROVAL)
                .lifecycleStatus(SubagentLifecycleStatus.ACTIVE)
                .publicationStatus(PublicationStatus.PENDING_APPROVAL)
                .savedBy("alice")
                .savedAt(now)
                .build();
    }

    private PublicationRequest pendingRequest(PublicationEntityType type, String entityId, String version) {
        Instant now = Instant.now();
        return PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(type)
                .entityId(entityId)
                .version(version)
                .canonicalName(entityId + "@" + version)
                .author("alice")
                .status(PublicationStatus.PENDING_APPROVAL)
                .approvalCount(0)
                .requiredApprovals(1)
                .createdAt(now)
                .updatedAt(now)
                .build();
    }
}
