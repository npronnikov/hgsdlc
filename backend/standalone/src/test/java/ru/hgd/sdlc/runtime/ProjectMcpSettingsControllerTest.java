package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.hasItem;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class ProjectMcpSettingsControllerTest extends RuntimeIntegrationTestBase {
    private String operatorToken;
    private String adminToken;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        jdbcTemplate.execute("DELETE FROM mcp_server_secrets");
        jdbcTemplate.execute("DELETE FROM mcp_server_settings");
        String repoUrl = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        operatorToken = loginAsTestUser();
        adminToken = loginAsAdmin();
        project = createProject(repoUrl);
    }

    @Test
    void projectServerOverridesGlobalAndIsHiddenFromOtherProjects() throws Exception {
        String name = "github";
        JsonNode global = create("/api/settings/mcp-servers", adminToken, name);
        JsonNode local = create("/api/projects/" + project.getId() + "/mcp-servers", operatorToken, name);
        Project other = createProject(projectRepoUrl(project));
        JsonNode otherLocal = create("/api/projects/" + other.getId() + "/mcp-servers", operatorToken, name);

        mockMvc.perform(post("/api/projects/{projectId}/mcp-servers", project.getId())
                        .header("Authorization", "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload(name)))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/projects/{projectId}/mcp-servers", project.getId())
                        .header("Authorization", "Bearer " + operatorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id=='" + global.path("id").asText() + "')].shadowed").value(hasItem(true)))
                .andExpect(jsonPath("$.data[?(@.id=='" + local.path("id").asText() + "')].scope").value(hasItem("PROJECT")));

        mockMvc.perform(get("/api/projects/{projectId}/mcp-servers", other.getId())
                        .header("Authorization", "Bearer " + operatorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id=='" + local.path("id").asText() + "')]").isEmpty())
                .andExpect(jsonPath("$.data[?(@.id=='" + otherLocal.path("id").asText() + "')]").exists());

        mockMvc.perform(get("/api/settings/mcp-servers")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id=='" + local.path("id").asText() + "')]").isEmpty());

        mockMvc.perform(patch("/api/projects/{projectId}/mcp-servers/{id}/enabled", other.getId(), local.path("id").asText())
                        .header("Authorization", "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", false,
                                "resource_version", local.path("resource_version").asLong()))))
                .andExpect(status().isNotFound());

        mockMvc.perform(patch("/api/settings/mcp-servers/{id}/enabled", local.path("id").asText())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", false,
                                "resource_version", local.path("resource_version").asLong()))))
                .andExpect(status().isNotFound());
    }

    @Test
    void productOwnerMayReadButCannotChangeProjectMcp() throws Exception {
        String username = "mcp-po-" + UUID.randomUUID();
        createTeamUser(username, "test", TeamRole.PRODUCT_OWNER, project.getTeamId());
        String token = login(username, "test");

        mockMvc.perform(get("/api/projects/{projectId}/mcp-servers", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/projects/{projectId}/mcp-servers", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("github")))
                .andExpect(status().isForbidden());
    }

    private JsonNode create(String path, String token, String name) throws Exception {
        String body = mockMvc.perform(post(path)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload(name)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data");
    }

    private String payload(String name) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "canonical_name", name,
                "enabled", true,
                "config", Map.of("connection", Map.of("type", "LOCAL_COMMAND", "command", "npx"))));
    }
}
