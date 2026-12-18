package ru.hgd.sdlc.adapters.rest.project;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesJpaRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.team.Team;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ProjectControllerTest extends RuntimeIntegrationTestBase {
    @Autowired private ProjectPublicationTemplatesJpaRepository templatesRepository;
    @SpyBean private ProjectRepository projectRepositorySpy;

    @Test
    void createGetAndUpdatePreserveEnvelopeContract() throws Exception {
        String token = loginAsTestUser();
        String providerId = createScmProvider(token, "Project Provider " + Instant.now().toEpochMilli());

        String createPayload = objectMapper.writeValueAsString(Map.of(
                "name", "Test Project",
                "description", "Test project description",
                "scm_provider_id", providerId,
                "repositories", List.of(Map.of(
                        "alias", "main",
                        "repo_url", "https://example.com/test.git",
                        "default_branch", "main"
                ))
        ));

        String createBody = mockMvc.perform(post("/api/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.id").exists())
                .andExpect(jsonPath("$.data.repo_url").doesNotExist())
                .andExpect(jsonPath("$.data.default_branch").doesNotExist())
                .andExpect(jsonPath("$.data.description").value("Test project description"))
                .andExpect(jsonPath("$.data.scm_provider_id").value(providerId))
                .andExpect(jsonPath("$.data.repositories[0].alias").value("main"))
                .andExpect(jsonPath("$.data.repositories[0].repo_url").value("https://example.com/test.git"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode created = objectMapper.readTree(createBody).path("data");
        UUID projectId = UUID.fromString(created.path("id").asText());
        long version = created.path("resource_version").asLong();

        mockMvc.perform(get("/api/projects/{projectId}", projectId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.id").value(projectId.toString()))
                .andExpect(jsonPath("$.data.description").value("Test project description"));

        String updatePayload = objectMapper.writeValueAsString(Map.of(
                "name", "Updated Project",
                "description", "Updated description",
                "resource_version", version
        ));

        mockMvc.perform(patch("/api/projects/{projectId}", projectId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updatePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.name").value("Updated Project"))
                .andExpect(jsonPath("$.data.description").value("Updated description"));
    }

    @Test
    void createRequiresScmProvider() throws Exception {
        String token = loginAsTestUser();
        String createPayload = objectMapper.writeValueAsString(Map.of(
                "name", "Project Without Provider",
                "description", "Should be rejected",
                "repositories", List.of(Map.of(
                        "alias", "main",
                        "repo_url", "https://example.com/no-provider.git",
                        "default_branch", "main"
                ))
        ));

        mockMvc.perform(post("/api/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("scm_provider_id is required"));
    }

    @Test
    void createRejectsRepositoryHostOutsideSelectedScmProviderHosts() throws Exception {
        String token = loginAsTestUser();
        String providerName = "Mismatch Provider " + Instant.now().toEpochMilli();
        String providerId = createScmProvider(token, providerName);
        String createPayload = objectMapper.writeValueAsString(Map.of(
                "name", "Mismatched Project",
                "description", "Should be rejected",
                "scm_provider_id", providerId,
                "repositories", List.of(Map.of(
                        "alias", "main",
                        "repo_url", "https://other.example.com/project.git",
                        "default_branch", "main"
                ))
        ));

        mockMvc.perform(post("/api/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value(
                        "repository \"main\" host other.example.com does not match SCM provider \"" + providerName
                                + "\" hosts: api.example.com, example.com"
                ));
    }

    @Test
    void listAndGetReturnSavedProjectRepositories() throws Exception {
        String token = loginAsTestUser();
        String providerId = createScmProvider(token, "Multi Repo Provider " + Instant.now().toEpochMilli());

        String createPayload = objectMapper.writeValueAsString(Map.of(
                "name", "Multi Repo Project",
                "description", "Uses multiple repositories",
                "scm_provider_id", providerId,
                "repositories", List.of(
                        Map.of(
                                "alias", "main",
                                "repo_url", "https://example.com/main.git",
                                "default_branch", "main"
                        ),
                        Map.of(
                                "alias", "docs",
                                "repo_url", "https://example.com/docs.git",
                                "default_branch", "develop"
                        )
                )
        ));

        String createBody = mockMvc.perform(post("/api/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                .content(createPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.repositories[0].alias").value("docs"))
                .andExpect(jsonPath("$.data.repositories[1].alias").value("main"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode created = objectMapper.readTree(createBody).path("data");
        UUID projectId = UUID.fromString(created.path("id").asText());

        mockMvc.perform(get("/api/projects/{projectId}", projectId)
                .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.repositories[0].alias").value("docs"))
                .andExpect(jsonPath("$.data.repositories[1].alias").value("main"))
                .andExpect(jsonPath("$.data.repositories[0].repo_url").value("https://example.com/docs.git"))
                .andExpect(jsonPath("$.data.repositories[0].default_branch").value("develop"));

        mockMvc.perform(get("/api/projects")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(projectId.toString()))
                .andExpect(jsonPath("$.data[0].scm_provider_id").value(providerId))
                .andExpect(jsonPath("$.data[0].repositories[0].alias").value("docs"))
                .andExpect(jsonPath("$.data[0].repositories[1].alias").value("main"))
                .andExpect(jsonPath("$.data[0].repositories[0].repo_url").value("https://example.com/docs.git"))
                .andExpect(jsonPath("$.data[0].repositories[0].default_branch").value("develop"));
    }

    @Test
    void teamMemberCanCreateProjectOnlyInOwnTeam() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "team_member_create_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        String providerId = createScmProvider(loginAsAdmin(), "Team Provider " + Instant.now().toEpochMilli());

        String createPayload = objectMapper.writeValueAsString(Map.of(
                "name", "Team Member Project",
                "description", "Created by team member",
                "scm_provider_id", providerId,
                "repositories", List.of(Map.of(
                        "alias", "main",
                        "repo_url", "https://example.com/team-member.git",
                        "default_branch", "main"
                ))
        ));

        mockMvc.perform(post("/api/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.team_id").value(ownTeam.getId().toString()));
    }

    @Test
    void teamMemberCannotCreateProjectInAnotherTeam() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        Team anotherTeam = createTeam("Other");
        String username = "team_member_blocked_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        String providerId = createScmProvider(loginAsAdmin(), "Other Team Provider " + Instant.now().toEpochMilli());

        String createPayload = objectMapper.writeValueAsString(Map.of(
                "name", "Wrong Team Project",
                "description", "Should be rejected",
                "scm_provider_id", providerId,
                "repositories", List.of(Map.of(
                        "alias", "main",
                        "repo_url", "https://example.com/wrong-team.git",
                        "default_branch", "main"
                )),
                "team_id", anotherTeam.getId().toString()
        ));

        mockMvc.perform(post("/api/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.message").value("TEAM_MEMBER can create projects only in own team"));
    }

    @Test
    void teamMemberCanUpdateOwnTeamProject() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "team_member_update_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/member-update.git", ownTeam.getId());

        String updatePayload = objectMapper.writeValueAsString(Map.of(
                "name", "Updated by Team Member",
                "description", "Team member can update own project",
                "resource_version", project.getResourceVersion()
        ));

        mockMvc.perform(patch("/api/projects/{projectId}", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updatePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Updated by Team Member"))
                .andExpect(jsonPath("$.data.description").value("Team member can update own project"));
    }

    @Test
    void teamMemberCanArchiveOwnTeamProject() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "team_member_archive_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/member-archive.git", ownTeam.getId());

        mockMvc.perform(post("/api/projects/{projectId}/archive", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("archived"));
    }

    @Test
    void teamMemberCanRestoreOwnArchivedProject() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "team_member_restore_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/member-restore.git", ownTeam.getId());

        mockMvc.perform(delete("/api/projects/{projectId}", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/projects/{projectId}/restore", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("active"));

        mockMvc.perform(get("/api/projects/{projectId}", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("active"));
    }

    @Test
    void teamMemberCanUpdateOwnTeamProjectRules() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "team_member_rules_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/member-rules.git", ownTeam.getId());

        String payload = objectMapper.writeValueAsString(Map.of(
                "rules_bootstrap_markdown", "# Team rules",
                "resource_version", project.getResourceVersion()
        ));

        mockMvc.perform(patch("/api/projects/{projectId}/rules", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rules_bootstrap_markdown").value("# Team rules"))
                .andExpect(jsonPath("$.data.project_type").value("MONOREPO"))
                .andExpect(jsonPath("$.data.repositories[0].alias").value("main"))
                .andExpect(jsonPath("$.data.generated_repository_rules_markdown").value(org.hamcrest.Matchers.containsString("main/AGENTS.md")));
    }

    @Test
    void getPublicationTemplatesReturnsDefaultsForAccessibleProject() throws Exception {
        settingsService.updateWorkspaceRoot(tempDir.toAbsolutePath().toString(), "test");
        String token = loginAsAdmin();
        Project project = createProject("https://example.com/templates-default.git");

        mockMvc.perform(get("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.publish_commit_message_template").value(org.hamcrest.Matchers.containsString("${run.id}")))
                .andExpect(jsonPath("$.data.publish_pr_title_template").value(org.hamcrest.Matchers.containsString("${run.id}")))
                .andExpect(jsonPath("$.data.publish_pr_body_template").value(org.hamcrest.Matchers.containsString("${run.feature_request}")))
                .andExpect(jsonPath("$.data.human_approval_commit_message_template").value(org.hamcrest.Matchers.containsString("${gate.id}")))
                .andExpect(jsonPath("$.data.takeover_snapshot_commit_message_template").value(org.hamcrest.Matchers.containsString("${gate.id}")))
                .andExpect(jsonPath("$.data.failure_snapshot_commit_message_template").value(org.hamcrest.Matchers.containsString("${snapshot.operation_id}")))
                .andExpect(jsonPath("$.data.publish_commit_message_is_default").value(true))
                .andExpect(jsonPath("$.data.publish_pr_title_is_default").value(true))
                .andExpect(jsonPath("$.data.publish_pr_body_is_default").value(true))
                .andExpect(jsonPath("$.data.human_approval_commit_message_is_default").value(true))
                .andExpect(jsonPath("$.data.takeover_snapshot_commit_message_is_default").value(true))
                .andExpect(jsonPath("$.data.failure_snapshot_commit_message_is_default").value(true));
    }

    @Test
    void getCommitSettingsReturnsTechnicalDefaultForEachProject() throws Exception {
        String token = loginAsAdmin();
        Project first = createProject("https://example.com/commit-settings-first.git");
        Project second = createProject("https://example.com/commit-settings-second.git");

        for (Project project : List.of(first, second)) {
            mockMvc.perform(get("/api/projects/{projectId}/commit-settings", project.getId())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.gate_commit_identity_mode").value("technical"))
                    .andExpect(jsonPath("$.data.resource_version").value(project.getResourceVersion()));
        }
    }

    @Test
    void patchCommitSettingsPersistsPlatformUserAndTemplateResetKeepsIt() throws Exception {
        String token = loginAsAdmin();
        Project project = createProject("https://example.com/commit-settings-save.git");
        Project other = createProject("https://example.com/commit-settings-other.git");
        String payload = objectMapper.writeValueAsString(Map.of(
                "gate_commit_identity_mode", "platform_user",
                "resource_version", project.getResourceVersion()));

        String body = mockMvc.perform(patch("/api/projects/{projectId}/commit-settings", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_commit_identity_mode").value("platform_user"))
                .andReturn().getResponse().getContentAsString();
        long savedVersion = objectMapper.readTree(body).path("data").path("resource_version").asLong(-1);
        org.junit.jupiter.api.Assertions.assertTrue(savedVersion > project.getResourceVersion());

        mockMvc.perform(put("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "publish_commit_message_template", "Commit ${run.id}",
                                "publish_pr_title_template", "Title ${run.id}",
                                "publish_pr_body_template", "Body ${run.feature_request}",
                                "human_approval_commit_message_template", "Approve ${gate.id}",
                                "takeover_snapshot_commit_message_template", "Takeover ${gate.id}",
                                "failure_snapshot_commit_message_template", "Failure ${run.id}"))))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertTrue(templatesRepository.existsById(project.getId()));
        mockMvc.perform(delete("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertFalse(templatesRepository.existsById(project.getId()));
        mockMvc.perform(get("/api/projects/{projectId}/commit-settings", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_commit_identity_mode").value("platform_user"))
                .andExpect(jsonPath("$.data.resource_version").value(savedVersion));
        mockMvc.perform(get("/api/projects/{projectId}/commit-settings", other.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_commit_identity_mode").value("technical"));
    }

    @Test
    void patchCommitSettingsRejectsStaleVersion() throws Exception {
        String token = loginAsAdmin();
        Project project = createProject("https://example.com/commit-settings-stale.git");
        String payload = objectMapper.writeValueAsString(Map.of(
                "gate_commit_identity_mode", "platform_user",
                "resource_version", project.getResourceVersion()));

        mockMvc.perform(patch("/api/projects/{projectId}/commit-settings", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/projects/{projectId}/commit-settings", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.message").value("resource_version mismatch"));
    }

    @Test
    void patchCommitSettingsMapsOptimisticSaveFailureToConflict() throws Exception {
        String token = loginAsAdmin();
        Project project = createProject("https://example.com/commit-settings-race.git");
        org.mockito.Mockito.doThrow(new ObjectOptimisticLockingFailureException(Project.class, project.getId()))
                .when(projectRepositorySpy).saveAndFlush(org.mockito.ArgumentMatchers.any(Project.class));

        mockMvc.perform(patch("/api/projects/{projectId}/commit-settings", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "gate_commit_identity_mode", "platform_user",
                                "resource_version", project.getResourceVersion()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.message").value("resource_version mismatch"));
    }

    @Test
    void patchCommitSettingsRequiresValidModeAndVersion() throws Exception {
        String token = loginAsAdmin();
        Project project = createProject("https://example.com/commit-settings-invalid.git");
        for (String mode : List.of("PLATFORM_USER", "unknown", "")) {
            mockMvc.perform(patch("/api/projects/{projectId}/commit-settings", project.getId())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "gate_commit_identity_mode", mode,
                                    "resource_version", project.getResourceVersion()))))
                    .andExpect(status().isBadRequest());
        }
        for (String payload : List.of("{}", "{\"gate_commit_identity_mode\":null}",
                "{\"gate_commit_identity_mode\":\"platform_user\"}")) {
            mockMvc.perform(patch("/api/projects/{projectId}/commit-settings", project.getId())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(get("/api/projects/{projectId}/commit-settings", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_commit_identity_mode").value("technical"));
    }

    @Test
    void commitSettingsUsePublicationTemplatePermissions() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "product_owner_commit_settings_" + UUID.randomUUID();
        createTeamUser(username, "admin", TeamRole.PRODUCT_OWNER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/commit-settings-forbidden.git", ownTeam.getId());
        String payload = objectMapper.writeValueAsString(Map.of(
                "gate_commit_identity_mode", "platform_user",
                "resource_version", project.getResourceVersion()));

        mockMvc.perform(get("/api/projects/{projectId}/commit-settings", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/projects/{projectId}/commit-settings", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden());
    }

    @Test
    void updatePublicationTemplatesPersistsMarkdownOverrides() throws Exception {
        settingsService.updateWorkspaceRoot(tempDir.toAbsolutePath().toString(), "test");
        String token = loginAsAdmin();
        Project project = createProject("https://example.com/templates-save.git");

        String payload = objectMapper.writeValueAsString(Map.of(
                "publish_commit_message_template", "Commit ${run.id}",
                "publish_pr_title_template", "Title ${run.id}",
                "publish_pr_body_template", "Body ${run.feature_request}",
                "human_approval_commit_message_template", "Approve ${gate.id}",
                "takeover_snapshot_commit_message_template", "Takeover ${gate.id}",
                "failure_snapshot_commit_message_template", "Failure ${run.id}"
        ));

        mockMvc.perform(put("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.publish_commit_message_is_default").value(false))
                .andExpect(jsonPath("$.data.publish_pr_title_is_default").value(false))
                .andExpect(jsonPath("$.data.publish_pr_body_is_default").value(false))
                .andExpect(jsonPath("$.data.human_approval_commit_message_is_default").value(false))
                .andExpect(jsonPath("$.data.takeover_snapshot_commit_message_is_default").value(false))
                .andExpect(jsonPath("$.data.failure_snapshot_commit_message_is_default").value(false));

        var row = templatesRepository.findById(project.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals("Commit ${run.id}", row.getPublishCommitMessage());
        org.junit.jupiter.api.Assertions.assertEquals("Title ${run.id}", row.getPublishPrTitle());
        org.junit.jupiter.api.Assertions.assertEquals("Body ${run.feature_request}", row.getPublishPrBody());
        org.junit.jupiter.api.Assertions.assertEquals("Approve ${gate.id}", row.getHumanApprovalCommitMessage());
        org.junit.jupiter.api.Assertions.assertEquals("Takeover ${gate.id}", row.getTakeoverSnapshotCommitMessage());
        org.junit.jupiter.api.Assertions.assertEquals("Failure ${run.id}", row.getFailureSnapshotCommitMessage());

        settingsService.updateWorkspaceRoot(tempDir.resolve("different-workspace").toAbsolutePath().toString(), "test");
        mockMvc.perform(get("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publish_pr_title_template").value("Title ${run.id}"));

        mockMvc.perform(put("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "publish_commit_message_template", "bad ${run.id",
                                "publish_pr_title_template", "Title", "publish_pr_body_template", "Body",
                                "human_approval_commit_message_template", "Approve",
                                "takeover_snapshot_commit_message_template", "Takeover",
                                "failure_snapshot_commit_message_template", "Failure"))))
                .andExpect(status().isBadRequest());
        org.junit.jupiter.api.Assertions.assertEquals("Commit ${run.id}",
                templatesRepository.findById(project.getId()).orElseThrow().getPublishCommitMessage());

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(delete("/api/projects/{projectId}/publication-templates", project.getId())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.publish_commit_message_is_default").value(true))
                    .andExpect(jsonPath("$.data.publish_pr_title_is_default").value(true))
                    .andExpect(jsonPath("$.data.publish_pr_body_is_default").value(true))
                    .andExpect(jsonPath("$.data.human_approval_commit_message_is_default").value(true))
                    .andExpect(jsonPath("$.data.takeover_snapshot_commit_message_is_default").value(true))
                    .andExpect(jsonPath("$.data.failure_snapshot_commit_message_is_default").value(true));
        }
        org.junit.jupiter.api.Assertions.assertFalse(templatesRepository.existsById(project.getId()));
    }

    @Test
    void updatePublicationTemplatesRequiresFifthValue() throws Exception {
        String token = loginAsAdmin();
        Project project = createProject("https://example.com/templates-required.git");
        var payload = objectMapper.createObjectNode()
                .put("publish_commit_message_template", "Commit")
                .put("publish_pr_title_template", "Title")
                .put("publish_pr_body_template", "Body")
                .put("human_approval_commit_message_template", "Approve");

        for (int state = 0; state < 3; state++) {
            if (state == 1) {
                payload.putNull("takeover_snapshot_commit_message_template");
            } else if (state == 2) {
                payload.put("takeover_snapshot_commit_message_template", " ");
            }
            mockMvc.perform(put("/api/projects/{projectId}/publication-templates", project.getId())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload.toString()))
                    .andExpect(status().isBadRequest());
            org.junit.jupiter.api.Assertions.assertFalse(templatesRepository.existsById(project.getId()));
        }
    }

    @Test
    void updatePublicationTemplatesRequiresFailureSnapshotValue() throws Exception {
        String token = loginAsAdmin();
        Project project = createProject("https://example.com/templates-failure-required.git");
        var payload = objectMapper.createObjectNode()
                .put("publish_commit_message_template", "Commit")
                .put("publish_pr_title_template", "Title")
                .put("publish_pr_body_template", "Body")
                .put("human_approval_commit_message_template", "Approve")
                .put("takeover_snapshot_commit_message_template", "Takeover");

        for (int state = 0; state < 3; state++) {
            if (state == 1) {
                payload.putNull("failure_snapshot_commit_message_template");
            } else if (state == 2) {
                payload.put("failure_snapshot_commit_message_template", " ");
            }
            mockMvc.perform(put("/api/projects/{projectId}/publication-templates", project.getId())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload.toString()))
                    .andExpect(status().isBadRequest());
            org.junit.jupiter.api.Assertions.assertFalse(templatesRepository.existsById(project.getId()));
        }
    }

    @Test
    void productOwnerCannotUpdatePublicationTemplates() throws Exception {
        settingsService.updateWorkspaceRoot(tempDir.toAbsolutePath().toString(), "test");
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "product_owner_templates_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.PRODUCT_OWNER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/templates-forbidden.git", ownTeam.getId());
        String adminToken = loginAsAdmin();

        String payload = objectMapper.writeValueAsString(Map.of(
                "publish_commit_message_template", "Commit ${run.id}",
                "publish_pr_title_template", "Title ${run.id}",
                "publish_pr_body_template", "Body ${run.feature_request}",
                "human_approval_commit_message_template", "Approve ${gate.id}",
                "takeover_snapshot_commit_message_template", "Takeover ${gate.id}",
                "failure_snapshot_commit_message_template", "Failure ${run.id}"
        ));

        mockMvc.perform(put("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        org.junit.jupiter.api.Assertions.assertTrue(templatesRepository.existsById(project.getId()));
    }

    @Test
    void missingProjectPublicationTemplatesReturnNotFoundForEveryOperation() throws Exception {
        String token = loginAsAdmin();
        UUID missing = UUID.randomUUID();
        mockMvc.perform(get("/api/projects/{projectId}/publication-templates", missing)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/projects/{projectId}/publication-templates", missing)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "publish_commit_message_template", "commit",
                                "publish_pr_title_template", "title",
                                "publish_pr_body_template", "body",
                                "human_approval_commit_message_template", "approval"))))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/projects/{projectId}/publication-templates", missing)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void inaccessibleProjectPublicationTemplatesReturnNotFoundForEveryOperation() throws Exception {
        Team otherTeam = createTeam("Template access other team");
        Project project = createProject("https://example.com/templates-other-team.git", otherTeam.getId());
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "template_other_team_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        mockMvc.perform(get("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "publish_commit_message_template", "commit",
                                "publish_pr_title_template", "title",
                                "publish_pr_body_template", "body",
                                "human_approval_commit_message_template", "approval"))))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/projects/{projectId}/publication-templates", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void rulesPatchReturnsResourceVersionAcceptedByNextRulesSave() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "team_member_rules_seq_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/member-rules-seq.git", ownTeam.getId());

        String firstPayload = objectMapper.writeValueAsString(Map.of(
                "rules_bootstrap_markdown", "# v1",
                "resource_version", project.getResourceVersion()
        ));

        String firstBody = mockMvc.perform(patch("/api/projects/{projectId}/rules", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstPayload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        long returnedVersion = objectMapper.readTree(firstBody).path("data").path("resource_version").asLong(-1);

        String secondPayload = objectMapper.writeValueAsString(Map.of(
                "rules_bootstrap_markdown", "# v2",
                "resource_version", returnedVersion
        ));

        mockMvc.perform(patch("/api/projects/{projectId}/rules", project.getId())
                        .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(secondPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rules_bootstrap_markdown").value("# v2"));
    }

    @Test
    void productOwnerCannotUpdateProjectRules() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "product_owner_rules_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.PRODUCT_OWNER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/product-owner-rules.git", ownTeam.getId());

        String payload = objectMapper.writeValueAsString(Map.of(
                "rules_bootstrap_markdown", "# blocked",
                "resource_version", project.getResourceVersion()
        ));

        mockMvc.perform(patch("/api/projects/{projectId}/rules", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.message").value("PRODUCT_OWNER cannot edit project rules"));
    }

    private String createScmProvider(String token, String name) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of(
                "name", name,
                "scm_provider", "github",
                "api_base_url", "https://api.example.com",
                "username", "git-bot",
                "api_token", "secret-token"
        ));

        String response = mockMvc.perform(post("/api/settings/scm-providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        return objectMapper.readTree(response).path("data").path("id").asText();
    }
}
