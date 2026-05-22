package ru.hgd.sdlc.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
class UserManagementControllerTest {
    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";


    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void unauthenticatedListUsersReturns401() throws Exception {
        mockMvc.perform(get("/api/admin/users"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void nonAdminCannotListUsers() throws Exception {
        String token = loginAs("test", "test");

        mockMvc.perform(get("/api/admin/users")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminCanListUsers() throws Exception {
        String token = loginAs("admin", "admin");

        mockMvc.perform(get("/api/admin/users")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void createUserReturns201() throws Exception {
        String token = loginAs("admin", "admin");
        String username = "usr-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

        String body = objectMapper.writeValueAsString(Map.of(
                "username", username,
                "display_name", "Test User",
                "password", "password123",
                "roles", List.of("FLOW_CONFIGURATOR")
        ));

        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.username").value(username))
                .andExpect(jsonPath("$.data.id").isString())
                .andExpect(jsonPath("$.data.enabled").value(true));
    }

    @Test
    void createDuplicateUsernameReturns409() throws Exception {        String token = loginAs("admin", "admin");
        String username = "dup-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

        String body = objectMapper.writeValueAsString(Map.of(
                "username", username,
                "display_name", "Dup User",
                "password", "password123",
                "roles", List.of("FLOW_CONFIGURATOR")
        ));

        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict());
    }

    @Test
    void createBenchmarkSystemUserIsRejected() throws Exception {
        String token = loginAs("admin", "admin");

        String body = objectMapper.writeValueAsString(Map.of(
                "username", "benchmark-system",
                "display_name", "Impostor",
                "password", "password123",
                "roles", List.of("FLOW_CONFIGURATOR")
        ));

        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void changeRoleUpdatesUser() throws Exception {
        String token = loginAs("admin", "admin");
        String username = "role-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

        UUID userId = createUser(token, username);

        String updateBody = objectMapper.writeValueAsString(Map.of(
                "team_role", "TEAM_MEMBER",
                "team_id", DEFAULT_TEAM_ID
        ));

        mockMvc.perform(patch("/api/admin/users/{userId}", userId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value(username))
                .andExpect(jsonPath("$.data.team_role").value("TEAM_MEMBER"))
                .andExpect(jsonPath("$.data.team_id").value(DEFAULT_TEAM_ID))
                .andExpect(jsonPath("$.data.roles[0]").value("TEAM_MEMBER"));
    }

    @Test
    void deleteUserReturns204() throws Exception {
        String token = loginAs("admin", "admin");
        String username = "del-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

        UUID userId = createUser(token, username);

        mockMvc.perform(delete("/api/admin/users/{userId}", userId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
    }

    private UUID createUser(String token, String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "username", username,
                "display_name", "Temp User",
                "password", "password123",
                "roles", List.of("FLOW_CONFIGURATOR")
        ));
        MvcResult result = mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        return UUID.fromString(data.path("id").asText());
    }

    private String loginAs(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of(
                "username", username,
                "password", password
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
