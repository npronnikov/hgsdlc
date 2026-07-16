package ru.hgd.sdlc.benchmark;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BenchmarkControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void unauthenticatedGetCasesReturns401() throws Exception {
        mockMvc.perform(get("/api/benchmark/cases"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listCasesReturnsArray() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/benchmark/cases")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void listRunsReturnsArray() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/benchmark/runs")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void createCaseReturns201() throws Exception {
        String token = loginAsTestUser();
        UUID projectId = createProject(token);

        String body = objectMapper.writeValueAsString(Map.of(
                "name", "Benchmark case " + UUID.randomUUID(),
                "instruction", "Implement feature X",
                "project_id", projectId.toString()
        ));

        mockMvc.perform(post("/api/benchmark/cases")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").isString())
                .andExpect(jsonPath("$.data.name").isString())
                .andExpect(jsonPath("$.data.instruction").value("Implement feature X"));
    }

    @Test
    void getNonExistentRunReturns404() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/benchmark/runs/{runId}", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    private UUID createProject(String token) throws Exception {
        String providerId = createScmProvider(token);
        String body = objectMapper.writeValueAsString(Map.of(
                "name", "Benchmark Test Project",
                "scm_provider_id", providerId,
                "repositories", List.of(Map.of(
                        "alias", "main",
                        "repo_url", "https://example.com/bench-test.git",
                        "default_branch", "main"
                ))
        ));
        MvcResult result = mockMvc.perform(post("/api/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        return UUID.fromString(data.path("id").asText());
    }

    private String createScmProvider(String token) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "name", "Benchmark Provider " + UUID.randomUUID(),
                "scm_provider", "github",
                "api_base_url", "https://api.example.com",
                "username", "git-bot",
                "api_token", "test-token"
        ));
        MvcResult result = mockMvc.perform(post("/api/settings/scm-providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        return data.path("id").asText();
    }

    private String loginAsTestUser() throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of(
                "username", "test",
                "password", "test"
        ));
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response).path("data").path("token").asText();
    }
}
