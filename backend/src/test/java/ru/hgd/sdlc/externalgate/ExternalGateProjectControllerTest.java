package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ExternalGateProjectControllerTest extends RuntimeIntegrationTestBase {
    private Project project;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        adminToken = loginAsTestUser();
        project = createProject("https://example.com/external-gate-project.git");
    }

    @Test
    void productOwnerCannotReadOrCreateAdaptersInOwnProject() throws Exception {
        var team = createTeam("external-gate-po");
        Project own = createProject("https://example.com/external-gate-po.git", team.getId());
        String username = "po-gate-" + UUID.randomUUID().toString().substring(0, 8);
        createTeamUser(username, "password123", TeamRole.PRODUCT_OWNER, team.getId());
        String token = login(username, "password123");
        String url = "/api/projects/" + own.getId() + "/external-gates/adapters";

        mockMvc.perform(get(url).header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(url).header("Authorization", "Bearer " + token)
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void missingAndForeignAdapterLookTheSameAndOldTeamRouteIsGone() throws Exception {
        String ownUrl = "/api/projects/" + project.getId() + "/external-gates/adapters";
        mockMvc.perform(get(ownUrl).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
        mockMvc.perform(get(ownUrl + "/jenkins@missing").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("not_found"));
        mockMvc.perform(get("/api/teams/" + project.getTeamId() + "/external-gates/adapters")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
    }
}
