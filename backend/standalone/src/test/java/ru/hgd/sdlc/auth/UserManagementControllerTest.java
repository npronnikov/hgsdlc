package ru.hgd.sdlc.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class UserManagementControllerTest {
    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";


    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;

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
        String username = "usr." + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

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
    void createDuplicateUsernameReturns409() throws Exception {
        String token = loginAs("admin", "admin");
        String username = "dup." + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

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

    @ParameterizedTest
    @ValueSource(strings = {".", "_"})
    void createUserNormalizesCaseAndAllowsSeparators(String separator) throws Exception {
        String token = loginAs("admin", "admin");
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String username = "Alice" + separator + suffix.toUpperCase();
        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody(username)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.username").value(username.toLowerCase()));
        loginAs(username.toLowerCase(), "password123");
    }

    @ParameterizedTest
    @ValueSource(strings = {" alice", "alice ", "ali ce", "алиса", "alice-smith",
            "alice@smith", ".alice", "alice.", "alice..smith", "_alice", "alice_",
            "alice__smith", "alice._smith", "alice_.smith", "K", "aliKe"})
    void createUserRejectsUnsafeLogin(String username) throws Exception {
        String token = loginAs("admin", "admin");
        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody(username)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createUserRejectsLoginLongerThan64Characters() throws Exception {
        String token = loginAs("admin", "admin");
        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody("a".repeat(65))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void historicalUsernameRemainsReadableAndCanLogIn() throws Exception {
        String username = "legacy-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        userRepository.save(User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName("Legacy User")
                .globalRole(GlobalRole.FLOW_CONFIGURATOR)
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .passwordHash(passwordEncoder.encode("password123"))
                .enabled(true)
                .createdAt(Instant.now())
                .build());

        String adminToken = loginAs("admin", "admin");
        mockMvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.username == '" + username + "')].username").value(username));
        String token = loginAs(username, "password123");
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value(username));
    }

    @Test
    void changeRoleUpdatesUser() throws Exception {
        String token = loginAs("admin", "admin");
        String username = "role." + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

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

    @ParameterizedTest
    @ValueSource(strings = {"PRODUCT_OWNER", "TEAM_MEMBER", "DEV", "QA", "SA"})
    void createAndUpdatePreserveExactTeamRole(String role) throws Exception {
        String token = loginAs("admin", "admin");
        String username = "team." + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "display_name", "Team user", "password", "password123",
                                "team_role", role, "team_id", DEFAULT_TEAM_ID))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.team_role").value(role))
                .andExpect(jsonPath("$.data.roles.length()").value(1))
                .andExpect(jsonPath("$.data.roles[0]").value(role))
                .andReturn();
        UUID updateTargetId = createUser(token, "change." + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        mockMvc.perform(patch("/api/admin/users/{userId}", updateTargetId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("team_role", role, "team_id", DEFAULT_TEAM_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.team_role").value(role))
                .andExpect(jsonPath("$.data.roles[0]").value(role));
        String teamToken = loginAs(username, "password123");
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roles.length()").value(1))
                .andExpect(jsonPath("$.data.roles[0]").value(role));
    }

    @Test
    void invalidTeamRoleAssignmentPreservesExistingUser() throws Exception {
        String token = loginAs("admin", "admin");
        UUID userId = createUser(token, "invalid." + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        for (Map<String, Object> assignment : List.<Map<String, Object>>of(
                Map.of("roles", List.of("PRODUCT_OWNER", "TEAM_MEMBER"), "team_id", DEFAULT_TEAM_ID),
                Map.of("roles", List.of("DEV", "QA"), "team_id", DEFAULT_TEAM_ID),
                Map.of("team_role", "DEV"),
                Map.of("roles", List.of("TEAM_MEMBER")),
                Map.of("global_role", "ADMIN", "team_role", "QA", "team_id", DEFAULT_TEAM_ID))) {
            mockMvc.perform(patch("/api/admin/users/{userId}", userId)
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(assignment)))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data[?(@.id == '" + userId + "')].global_role").value("FLOW_CONFIGURATOR"));
    }

    @Test
    void deleteUserReturns204() throws Exception {
        String token = loginAs("admin", "admin");
        String username = "del." + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

        UUID userId = createUser(token, username);
        String userToken = loginAs(username, "password123");

        mockMvc.perform(delete("/api/admin/users/{userId}", userId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void passwordChangeAndDisableRevokeAllExistingSessions() throws Exception {
        String admin = loginAs("admin", "admin");
        String username = "revoke." + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        UUID userId = createUser(admin, username);
        String first = loginAs(username, "password123");
        String second = loginAs(username, "password123");

        mockMvc.perform(put("/api/admin/users/{userId}/password", userId)
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", "replacement123"))))
                .andExpect(status().isNoContent());
        for (String token : List.of(first, second)) {
            mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                    .andExpect(status().isUnauthorized());
        }
        String current = loginAs(username, "replacement123");
        mockMvc.perform(patch("/api/admin/users/{userId}", userId)
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", false, "reason", "left the project"))))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + current))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", "replacement123"))))
                .andExpect(status().isUnauthorized());
    }

    // причина блокировки — необязательный контекст из интерфейса: его читает только журнал действий,
    // запрос без причины блокировку выполняет
    @Test
    void blockWithoutAReasonIsAccepted() throws Exception {
        String admin = loginAs("admin", "admin");
        String username = "reason." + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        UUID userId = createUser(admin, username);
        String token = loginAs(username, "password123");

        mockMvc.perform(patch("/api/admin/users/{userId}", userId)
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));
        // блокировка действует сразу: выданный вход отозван
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());

        // причина из одних пробелов и сохранение уже отключённой учётной записи — то же самое
        mockMvc.perform(patch("/api/admin/users/{userId}", userId)
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"display_name\":\"Renamed While Blocked\",\"enabled\":false,\"reason\":\"   \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.display_name").value("Renamed While Blocked"))
                .andExpect(jsonPath("$.data.enabled").value(false));
    }

    private JsonNode findUser(String token, String username) throws Exception {
        JsonNode users = objectMapper.readTree(mockMvc.perform(get("/api/admin/users")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        for (JsonNode user : users) {
            if (username.equals(user.path("username").asText())) {
                return user;
            }
        }
        throw new AssertionError("no account " + username + " in the list");
    }

    private UUID createUser(String token, String username) throws Exception {
        String body = createBody(username);
        MvcResult result = mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        return UUID.fromString(data.path("id").asText());
    }

    private String createBody(String username) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "username", username,
                "display_name", "Temp User",
                "password", "password123",
                "roles", List.of("FLOW_CONFIGURATOR")
        ));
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
