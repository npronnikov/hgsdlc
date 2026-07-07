package ru.hgd.sdlc.catalog;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FlowControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void unauthenticatedGetFlowsReturns401() throws Exception {
        mockMvc.perform(get("/api/flows"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listFlowsReturnsArray() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/flows")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void queryFlowsReturnsEnvelope() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/flows/query")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.has_more").isBoolean());
    }

    @Test
    void getFlowByIdReturns404WhenMissing() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/flows/nonexistent-flow-xyz")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void rulesCatalogEndpointIsUnavailable() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/rules")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void saveFlowCreatesVersion() throws Exception {
        String token = loginAsTestUser();
        String flowId = "flow-ctrl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String flowYaml = minimalFlowYaml(flowId);

        var bodyMap = new java.util.HashMap<String, Object>();
        bodyMap.put("flow_id", flowId);
        bodyMap.put("flow_yaml", flowYaml);
        bodyMap.put("resource_version", 0);
        bodyMap.put("coding_agent", "stub");
        bodyMap.put("team_code", "qa");
        bodyMap.put("platform_code", "BACK");
        bodyMap.put("tags", List.of());
        bodyMap.put("flow_kind", "analysis");
        bodyMap.put("risk_level", "low");
        bodyMap.put("scope", "organization");
        bodyMap.put("lifecycle_status", "ACTIVE");
        String body = objectMapper.writeValueAsString(bodyMap);

        mockMvc.perform(post("/api/flows/{flowId}/save", flowId)
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.flow_id").value(flowId))
                .andExpect(jsonPath("$.data.version").isString());
    }

    @Test
    void saveFlowWithoutIdempotencyKeyReturns400() throws Exception {
        String token = loginAsTestUser();
        String flowId = "flow-ctrl-noidempotency";

        String body = objectMapper.writeValueAsString(Map.of(
                "flow_yaml", minimalFlowYaml(flowId)
        ));

        mockMvc.perform(post("/api/flows/{flowId}/save", flowId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deprecateFlowReturns403ForTeamMember() throws Exception {
        String username = "team-member-" + UUID.randomUUID().toString().substring(0, 8);
        userRepository.save(User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .role(Role.TEAM_MEMBER)
                .roles(Set.of(Role.TEAM_MEMBER))
                .passwordHash(passwordEncoder.encode("secret"))
                .enabled(true)
                .createdAt(Instant.now())
                .build());
        String token = login(username, "secret");
        String flowId = "flow-ctrl-forbidden";

        mockMvc.perform(post("/api/flows/{flowId}/deprecate", flowId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden"));
    }

    private String minimalFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Controller Test Flow
                description: Flow controller test
                status: draft
                start_node_id: done
                failure_node_id: done
                rule_refs: []
                fail_on_missing_declared_output: false
                fail_on_missing_expected_mutation: false

                nodes:
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String loginAsTestUser() throws Exception {
        return login("test", "test");
    }

    private String login(String username, String password) throws Exception {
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
