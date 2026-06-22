package ru.hgd.sdlc.adapters.rest.settings;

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
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SettingsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void runtimeAndAgentCommandUseEnvelopeContract() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.workspace_root").exists())
                .andExpect(jsonPath("$.data.coding_agent").exists());

        mockMvc.perform(get("/api/settings/runtime/agent-command")
                        .header("Authorization", "Bearer " + token)
                        .queryParam("coding_agent", "qwen"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.coding_agent").value("qwen"))
                .andExpect(jsonPath("$.data.agent_launch_command").exists());
    }

    @Test
    void publishModesEndpointIncludesDirectPush() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/settings/publish-modes")
                        .header("Authorization", "Bearer " + token)
                        .queryParam("context", "run_launch"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.options[*].value")
                        .value(org.hamcrest.Matchers.hasItem("direct_push")));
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
