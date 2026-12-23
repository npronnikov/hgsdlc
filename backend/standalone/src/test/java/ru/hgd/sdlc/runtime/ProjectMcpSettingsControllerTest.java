package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticsPort;
import ru.hgd.sdlc.application.settings.mcp.McpServerSecretRepository;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.hasItem;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class ProjectMcpSettingsControllerTest extends RuntimeIntegrationTestBase {
    @MockBean
    private McpDiagnosticsPort diagnosticAgent;

    private String operatorToken;
    private String adminToken;
    private Project project;

    @Autowired
    private McpServerSecretRepository secrets;

    @Autowired
    private SecretStorePort secretStore;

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

    @Test
    void resetProjectCredentialsAppearEmptyAndCanBeReenteredIndependently() throws Exception {
        String path = "/api/projects/" + project.getId() + "/mcp-servers";
        String payload = """
                {"canonical_name":"github","enabled":true,"config":{
                    "connection":{"type":"REMOTE_ENDPOINT","url":"https://mcp.example.com",
                        "auth":{"type":"BEARER","token":{"kind":"SECRET","value":"old-bearer"}}},
                    "headers":[{"name":"X-Api-Key","value":{"kind":"SECRET","value":"header-secret"}}]
                }}
                """;
        String createBody = mockMvc.perform(post(path)
                        .header("Authorization", "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        Assertions.assertFalse(createBody.contains("old-bearer"));
        Assertions.assertFalse(createBody.contains("header-secret"));
        JsonNode created = objectMapper.readTree(createBody).path("data");
        UUID serverId = UUID.fromString(created.path("id").asText());
        UUID oldBearerId = UUID.fromString(created.at("/config/connection/auth/token/secret_id").asText());
        UUID headerId = UUID.fromString(created.at("/config/headers/0/value/secret_id").asText());
        // Simulate the credential being reset in a prior schema upgrade.
        secretStore.delete(secrets.findById(oldBearerId).orElseThrow().getSecretRef());
        jdbcTemplate.update("UPDATE mcp_server_secrets SET secret_ref = NULL WHERE id = ?", oldBearerId);
        // A draft opened before the reset must not use a credential that is no longer available.
        mockMvc.perform(post(path + "/diagnose")
                        .header("Authorization", "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("canonical_name", "github",
                                "server_id", serverId, "config", created.path("config")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stage").value("CONFIGURATION"))
                .andExpect(jsonPath("$.data.error_code").value("SECRET_UNAVAILABLE"));

        String listBody = mockMvc.perform(get(path)
                        .header("Authorization", "Bearer " + operatorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode listed = objectMapper.readTree(listBody).path("data").get(0);
        Assertions.assertEquals(serverId.toString(), listed.path("id").asText());
        Assertions.assertEquals("SECRET", listed.at("/config/connection/auth/token/kind").asText());
        Assertions.assertTrue(listed.at("/config/connection/auth/token/secret_id").isMissingNode());
        Assertions.assertEquals(headerId.toString(), listed.at("/config/headers/0/value/secret_id").asText());
        Assertions.assertFalse(listBody.contains("encdb://"));

        String updatedBody = mockMvc.perform(put(path + "/" + serverId)
                        .header("Authorization", "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"canonical_name":"github","enabled":true,"resource_version":%d,"config":{
                                    "connection":{"type":"REMOTE_ENDPOINT","url":"https://mcp.example.com",
                                        "auth":{"type":"BEARER","token":{"kind":"SECRET","value":"new-bearer"}}},
                                    "headers":[{"name":"X-Api-Key","value":{"kind":"SECRET","secret_id":"%s"}}]
                                }}
                                """.formatted(created.path("resource_version").asLong(), headerId)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode updated = objectMapper.readTree(updatedBody).path("data");
        UUID newBearerId = UUID.fromString(updated.at("/config/connection/auth/token/secret_id").asText());
        Assertions.assertNotEquals(oldBearerId, newBearerId);
        Assertions.assertEquals("new-bearer", secrets.resolve(newBearerId).orElseThrow());
        Assertions.assertEquals("header-secret", secrets.resolve(headerId).orElseThrow());
        Assertions.assertTrue(secrets.resolve(oldBearerId).isEmpty());
        Assertions.assertFalse(updatedBody.contains("new-bearer"));
    }

    @Test
    void diagnosticsUseManagePermissionsAndDoNotPersistDrafts() throws Exception {
        when(diagnosticAgent.diagnose(eq("draft"),
                any(), anyMap(), any()))
                .thenReturn(McpDiagnosticResult.unconfirmed());
        String body = objectMapper.writeValueAsString(Map.of("canonical_name", "draft",
                "config", Map.of("connection", Map.of("type", "LOCAL_COMMAND", "command", "hgsdlc-mcp-command-does-not-exist"))));
        mockMvc.perform(post("/api/settings/mcp-servers/diagnose")
                        .header("Authorization", "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/settings/mcp-servers/diagnose")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(false))
                .andExpect(jsonPath("$.data.stage").value("AGENT_STATUS"))
                .andExpect(jsonPath("$.data.error").doesNotExist());
        mockMvc.perform(post("/api/projects/{projectId}/mcp-servers/diagnose", project.getId())
                        .header("Authorization", "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        // Authorized project managers get configuration feedback; access checks happen first.
        var http = Map.of("connection", Map.of("type", "REMOTE_ENDPOINT", "url", "file:///unused"));
        mockMvc.perform(post("/api/projects/{projectId}/mcp-servers/diagnose", project.getId())
                        .header("Authorization", "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("canonical_name", "http", "config", http))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stage").value("CONFIGURATION"));
        String username = "diagnose-po-" + UUID.randomUUID();
        createTeamUser(username, "test", TeamRole.PRODUCT_OWNER, project.getTeamId());
        mockMvc.perform(post("/api/projects/{projectId}/mcp-servers/diagnose", project.getId())
                        .header("Authorization", "Bearer " + login(username, "test"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        org.junit.jupiter.api.Assertions.assertEquals(0,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM mcp_server_settings", Integer.class));
    }

    @Test
    void projectCheckRejectsAnInheritedGlobalServer() throws Exception {
        JsonNode global = create("/api/settings/mcp-servers", adminToken, "local");
        String body = objectMapper.writeValueAsString(Map.of("canonical_name", "local", "server_id", global.path("id").asText(),
                "config", Map.of("connection", Map.of("type", "REMOTE_ENDPOINT", "url", "https://example.invalid"))));

        mockMvc.perform(post("/api/projects/{projectId}/mcp-servers/diagnose", project.getId())
                        .header("Authorization", "Bearer " + operatorToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNotFound());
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
