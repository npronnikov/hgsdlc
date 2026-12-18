package ru.hgd.sdlc.adapters.rest.project;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ProjectRulesTemplateControllerTest extends RuntimeIntegrationTestBase {

    @Test
    void unauthenticatedGetTemplateReturns401() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        Project project = createProject("https://example.com/rules-template-unauth.git", ownTeam.getId());

        mockMvc.perform(get("/api/projects/{projectId}/rules/templates/{provider}", project.getId(), "claude"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void teamMemberCanLoadProjectRulesTemplateForProvider() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "team_member_rules_template_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/rules-template-load.git", ownTeam.getId());

        mockMvc.perform(get("/api/projects/{projectId}/rules/templates/{provider}", project.getId(), "claude")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provider").value("claude"))
                .andExpect(jsonPath("$.data.target_file").value("CLAUDE.md"))
                .andExpect(jsonPath("$.data.template").isString())
                .andExpect(jsonPath("$.data.template").value(org.hamcrest.Matchers.containsString("runtime_file: CLAUDE.md")));
    }

    @Test
    void teamMemberCanLoadOpenCodeProjectRulesTemplate() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "team_member_opencode_rules_template_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/opencode-rules-template-load.git", ownTeam.getId());

        mockMvc.perform(get("/api/projects/{projectId}/rules/templates/{provider}", project.getId(), "opencode")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provider").value("opencode"))
                .andExpect(jsonPath("$.data.target_file").value("AGENTS.md"))
                .andExpect(jsonPath("$.data.template").value(org.hamcrest.Matchers.containsString("runtime_file: AGENTS.md")));
    }

    @Test
    void unknownProviderReturns400() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        String username = "team_member_rules_template_bad_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");
        Project project = createProject("https://example.com/rules-template-bad.git", ownTeam.getId());

        mockMvc.perform(get("/api/projects/{projectId}/rules/templates/{provider}", project.getId(), "unknown-provider")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
    }
}
