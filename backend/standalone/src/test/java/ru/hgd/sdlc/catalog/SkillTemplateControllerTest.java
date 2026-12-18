package ru.hgd.sdlc.catalog;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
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
class SkillTemplateControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void unauthenticatedGetTemplateReturns401() throws Exception {
        mockMvc.perform(get("/api/skill-templates/claude"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getTemplateForValidProviderReturnsContent() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/skill-templates/claude")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provider").value("claude"))
                .andExpect(jsonPath("$.data.template").isString())
                .andExpect(jsonPath("$.data.frontmatterSummary").isArray());
    }

    @Test
    void getTemplateForCodexProviderReturnsContent() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/skill-templates/codex")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provider").value("codex"))
                .andExpect(jsonPath("$.data.template").isString())
                .andExpect(jsonPath("$.data.frontmatterSummary").isArray());
    }

    @Test
    void getTemplateForOpenCodeProviderReturnsContent() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/skill-templates/opencode")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provider").value("opencode"))
                .andExpect(jsonPath("$.data.template").value(org.hamcrest.Matchers.containsString("name:")))
                .andExpect(jsonPath("$.data.frontmatterSummary").isArray());
    }

    @Test
    void getTemplateForUnknownProviderReturns400() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/skill-templates/unknown-provider")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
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
