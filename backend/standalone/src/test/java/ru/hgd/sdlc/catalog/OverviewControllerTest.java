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
class OverviewControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void unauthenticatedGetOverviewReturns401() throws Exception {
        mockMvc.perform(get("/api/overview"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getOverviewReturnsCorrectStructure() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/overview")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.metrics").exists())
                .andExpect(jsonPath("$.data.metrics.active_runs").isNumber())
                .andExpect(jsonPath("$.data.metrics.published_flows").isNumber())
                .andExpect(jsonPath("$.data.health").exists())
                .andExpect(jsonPath("$.data.health.status").isString())
                .andExpect(jsonPath("$.data.recent_runs").isArray())
                .andExpect(jsonPath("$.data.gate_inbox").isArray());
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
