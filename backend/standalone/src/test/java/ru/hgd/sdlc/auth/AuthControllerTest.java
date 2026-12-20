package ru.hgd.sdlc.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class AuthControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void loginMeLogoutFlow() throws Exception {
        String loginPayload = objectMapper.writeValueAsString(new LoginPayload("test", "test"));

        String token = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").exists())
                .andExpect(jsonPath("$.data.user.username").value("test"))
                .andExpect(jsonPath("$.data.user.permissions.catalog_view").value(true))
                .andExpect(jsonPath("$.data.user.permissions.users_manage").value(false))
                .andReturn()
                .getResponse()
                .getContentAsString();

        String extracted = objectMapper.readTree(token).path("data").path("token").asText();
        UUID.fromString(extracted);
        String digest = SessionTokenHasher.hash(extracted);
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + digest))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + extracted))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("test"))
                .andExpect(jsonPath("$.data.permissions.catalog_view").value(true))
                .andExpect(jsonPath("$.data.permissions.users_manage").value(false));

        mockMvc.perform(get("/api/auth/role-catalog")
                        .header("Authorization", "Bearer " + extracted)
                        .header("Accept-Language", "ru"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defaults.approval_assignee").value("TEAM_MEMBER"))
                .andExpect(jsonPath("$.data.defaults.approval_assignee_roles",
                        org.hamcrest.Matchers.contains("TEAM_MEMBER", "DEV", "QA", "SA")))
                .andExpect(jsonPath("$.data.defaults.human_input_roles",
                        org.hamcrest.Matchers.contains("TEAM_MEMBER", "DEV", "QA", "SA")))
                .andExpect(jsonPath("$.data.assignments.human_input_roles", org.hamcrest.Matchers.hasItems("DEV", "QA", "SA")))
                .andExpect(jsonPath("$.data.roles[0].label").value("Администратор"));

        mockMvc.perform(get("/api/auth/role-catalog")
                        .header("Authorization", "Bearer " + extracted)
                        .header("Accept-Language", "de"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roles[0].label").value("Administrator"));

        mockMvc.perform(post("/api/auth/logout")
                        .header("Authorization", "Bearer " + extracted))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + extracted))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void expiredSessionTokenIsDeniedUntilItIsPruned() throws Exception {
        String loginPayload = objectMapper.writeValueAsString(new LoginPayload("test", "test"));
        String login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(loginPayload))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = objectMapper.readTree(login).path("data").path("token").asText();
        String digest = SessionTokenHasher.hash(token);
        jdbc.update("UPDATE sessions SET expires_at = ? WHERE token_hash = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), digest);
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
        jdbc.update("DELETE FROM sessions WHERE token_hash = ?", digest);
    }

    @Test
    void anonymousCatalogRequestIsDenied() throws Exception {
        mockMvc.perform(get("/api/auth/role-catalog")).andExpect(status().isUnauthorized());
    }

    @Test
    void reservedBenchmarkSystemLoginIsDenied() throws Exception {
        String loginPayload = objectMapper.writeValueAsString(
                new LoginPayload("benchmark-system", "whatever1"));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginPayload))
                .andExpect(status().isUnauthorized());
    }

    private record LoginPayload(String username, String password) {
    }
}
