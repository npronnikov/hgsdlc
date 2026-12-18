package ru.hgd.sdlc.catalog;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

/**
 * HTTP-контракт отзыва заявки на публикацию: коды ответов, а не только доменное поведение
 * (последнее покрыто PublicationServiceTest на моках).
 *
 * <p>Проверяет ровно то, за чем эндпоинт и заводился: автор снимает свою заявку, посторонний
 * получает 403 (а не 400 и не 404, по которому можно было бы перебором находить заявки),
 * повторный отзыв конфликтует.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class PublicationWithdrawControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private SkillRepository skillRepository;

    @Autowired
    private PublicationRepository publicationRepository;

    @Test
    void authorWithdrawsOwnRequestAndDraftBecomesEditableAgain() throws Exception {
        String skillId = "withdraw-skill-" + suffix();
        seedPendingSkill(skillId, "test");
        String token = login("test", "test");

        mockMvc.perform(post("/api/publications/skills/{id}/versions/{v}/withdraw", skillId, "0.1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publication_status").value("draft"));

        SkillVersion reloaded = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, "0.1")
                .orElseThrow();
        // Ровно эти поля снимают блокировку SkillService.ensureDraftIsEditable.
        org.junit.jupiter.api.Assertions.assertEquals(SkillStatus.DRAFT, reloaded.getStatus());
        org.junit.jupiter.api.Assertions.assertEquals(
                SkillApprovalStatus.DRAFT, reloaded.getApprovalStatus());
        org.junit.jupiter.api.Assertions.assertEquals(
                PublicationStatus.DRAFT, reloaded.getPublicationStatus());
    }

    @Test
    void strangerGets403NotFoundLeakingWhetherRequestExists() throws Exception {
        String skillId = "withdraw-forbidden-" + suffix();
        seedPendingSkill(skillId, "someone-else");
        String outsider = teamMember();
        String token = login(outsider, "secret");

        // Существующая чужая заявка — 403.
        mockMvc.perform(post("/api/publications/skills/{id}/versions/{v}/withdraw", skillId, "0.1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        // Несуществующая — тоже 403, иначе по разнице кодов перебором находятся заявки на аппруве.
        mockMvc.perform(post("/api/publications/skills/{id}/versions/{v}/withdraw",
                        "no-such-skill-" + suffix(), "0.1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void secondWithdrawConflicts() throws Exception {
        String skillId = "withdraw-twice-" + suffix();
        seedPendingSkill(skillId, "test");
        String token = login("test", "test");

        mockMvc.perform(post("/api/publications/skills/{id}/versions/{v}/withdraw", skillId, "0.1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        // Заявка уже не PENDING_APPROVAL — второй отзыв не должен молча «успеть».
        mockMvc.perform(post("/api/publications/skills/{id}/versions/{v}/withdraw", skillId, "0.1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void includeDraftsIsForbiddenForNonPlatformOperator() throws Exception {
        String outsider = teamMember();
        String token = login(outsider, "secret");

        mockMvc.perform(get("/api/skills").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/skills?include_drafts=true").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/subagents?include_drafts=true").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void includeDraftsReturnsDraftAlongsidePublishedVersion() throws Exception {
        String skillId = "include-drafts-" + suffix();
        seedSkill(skillId, "1.0", SkillStatus.PUBLISHED, SkillApprovalStatus.PUBLISHED, PublicationStatus.PUBLISHED);
        seedSkill(skillId, "1.1", SkillStatus.DRAFT, SkillApprovalStatus.DRAFT, PublicationStatus.DRAFT);
        String token = login("test", "test");

        // Без флага listLatest отдаёт по одному элементу на skillId, published выигрывает.
        String withoutDrafts = mockMvc.perform(get("/api/skills")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(withoutDrafts.contains(skillId + "@1.0"));
        org.junit.jupiter.api.Assertions.assertFalse(withoutDrafts.contains(skillId + "@1.1"));

        // С флагом — обе версии: иначе черновик поверх опубликованной в пикер не попадает.
        String withDrafts = mockMvc.perform(get("/api/skills?include_drafts=true")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(withDrafts.contains(skillId + "@1.0"));
        org.junit.jupiter.api.Assertions.assertTrue(withDrafts.contains(skillId + "@1.1"));
    }

    // ── fixtures ─────────────────────────────────────────────────────────────

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private void seedPendingSkill(String skillId, String author) {
        seedSkill(skillId, "0.1", SkillStatus.DRAFT,
                SkillApprovalStatus.PENDING_APPROVAL, PublicationStatus.PENDING_APPROVAL);
        publicationRepository.saveRequest(PublicationRequest.builder()
                .id(UUID.randomUUID())
                .entityType(PublicationEntityType.SKILL)
                .entityId(skillId)
                .version("0.1")
                .canonicalName(skillId + "@0.1")
                .author(author)
                .status(PublicationStatus.PENDING_APPROVAL)
                .approvalCount(0)
                .requiredApprovals(1)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
    }

    private void seedSkill(
            String skillId,
            String version,
            SkillStatus status,
            SkillApprovalStatus approvalStatus,
            PublicationStatus publicationStatus
    ) {
        skillRepository.save(SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId(skillId)
                .version(version)
                .canonicalName(skillId + "@" + version)
                .name(skillId)
                .description("fixture")
                .codingAgent(ru.hgd.sdlc.domain.catalog.skill.SkillProvider.CLAUDE)
                .teamCode("team-a")
                .platformCode("BACK")
                .scope("organization")
                .skillKind("generic")
                .status(status)
                .approvalStatus(approvalStatus)
                .publicationStatus(publicationStatus)
                .skillMarkdown("---\nname: " + skillId + "\n---\nbody\n")
                .savedAt(Instant.now())
                .savedBy("test")
                .build());
    }

    private String teamMember() {
        String username = "tm-" + suffix();
        userRepository.save(User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .role(Role.TEAM_MEMBER)
                .roles(Set.of(Role.TEAM_MEMBER))
                .passwordHash(passwordEncoder.encode("secret"))
                .enabled(true)
                .createdAt(Instant.now())
                .build());
        return username;
    }

    private String login(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).path("data").path("token").asText();
    }
}
