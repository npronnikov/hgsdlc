package ru.hgd.sdlc.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ApiSmokeTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void actuatorHealthIsAvailable() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void securedEndpointsRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/projects"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void authLoginStillWorks() throws Exception {
        String payload = objectMapper.writeValueAsString(new LoginPayload("test", "test"));
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.token").exists())
                .andExpect(jsonPath("$.data.user.username").value("test"));
    }

    @Test
    void appVersionReturnsReleaseNotesAndBuildCommit() throws Exception {
        String token = loginToken();

        mockMvc.perform(get("/api/system/version")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.version").value("2.5.0"))
                .andExpect(jsonPath("$.data.nightly").value(false))
                .andExpect(jsonPath("$.data.release_notes").value(org.hamcrest.Matchers.startsWith("## Версия 2.5.0")))
                .andExpect(jsonPath("$.data.release_notes").value(org.hamcrest.Matchers.containsString("## Версия 2.4.0")))
                .andExpect(jsonPath("$.data.release_notes").value(org.hamcrest.Matchers.containsString("## Версия 2.3.1")))
                .andExpect(jsonPath("$.data.release_notes").value(org.hamcrest.Matchers.containsString("## Версия 2.3.0")))
                .andExpect(jsonPath("$.data.release_notes").value(org.hamcrest.Matchers.containsString("MCP servers")))
                .andExpect(jsonPath("$.data.commit_sha").exists())
                .andExpect(jsonPath("$.data.commit_sha_short").exists());
    }

    private String loginToken() throws Exception {
        String payload = objectMapper.writeValueAsString(new LoginPayload("test", "test"));
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response).path("data").path("token").asText();
    }

    private record LoginPayload(String username, String password) {
    }
}
