package ru.hgd.sdlc.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V13: catalog pagination cursor — битый timestamp/UUID возвращают штатный 400
 * с query-нарушением вместо internal_error на всех трёх каталожных endpoints.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CatalogCursorErrorTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void brokenCursorTimestampIsRejectedOnAllCatalogEndpoints() throws Exception {
        String token = login();
        String uuid = java.util.UUID.randomUUID().toString();
        for (String endpoint : new String[]{"/api/flows/query", "/api/skills/query", "/api/subagents/query"}) {
            mockMvc.perform(get(endpoint).param("cursor", "not-a-date|" + uuid)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("validation_error"))
                    .andExpect(jsonPath("$.error.details.violations[0].code").value("invalid_format"))
                    .andExpect(jsonPath("$.error.details.violations[0].location").value("query"))
                    .andExpect(jsonPath("$.error.details.violations[0].path").value("/cursor"))
                    .andExpect(jsonPath("$.error.details.violations[0].message")
                            .value(org.hamcrest.Matchers.containsString("timestamp")));
        }
    }

    @Test
    void brokenCursorUuidIsRejectedWithDistinctReason() throws Exception {
        String token = login();
        mockMvc.perform(get("/api/flows/query").param("cursor", java.time.Instant.now() + "|not-a-uuid")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.violations[0].message")
                        .value(org.hamcrest.Matchers.containsString("UUID")));
    }

    @Test
    void validCursorPassesParsingOnAllCatalogEndpoints() throws Exception {
        String token = login();
        String cursor = java.time.Instant.now() + "|" + java.util.UUID.randomUUID();
        for (String endpoint : new String[]{"/api/flows/query", "/api/skills/query", "/api/subagents/query"}) {
            mockMvc.perform(get(endpoint).param("cursor", cursor)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk());
        }
    }

    private String login() throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("username", "test", "password", "test"));
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).path("data").path("token").asText();
    }
}
