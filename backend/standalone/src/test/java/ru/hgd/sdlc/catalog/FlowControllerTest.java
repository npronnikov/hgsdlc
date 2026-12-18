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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class FlowControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private WorkflowRepository workflowJpaRepository;

    @Autowired
    private SettingsService settingsService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void readOnlyValidationNormalizesAssignmentsWithoutSavingAndKeepsErrors() throws Exception {
        String token = loginAsTestUser();
        String yaml = """
                id: check-flow
                version: "1.0"
                canonical_name: check-flow@1.0
                title: Check flow
                start_node_id: review
                failure_node_id: done
                nodes:
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    assignee: product_owner
                    reviewers: [dev, qa]
                    on_approve: {transition: done}
                    on_rework: {transition: done}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """;
        long count = workflowJpaRepository.findAllByOrderBySavedAtDesc().size();
        mockMvc.perform(post("/api/flows/validate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("flow_yaml", yaml))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(true))
                .andExpect(jsonPath("$.data.normalized_assignments.review.assignee").value("PRODUCT_OWNER"))
                .andExpect(jsonPath("$.data.normalized_assignments.review.reviewers[0]").value("DEV"));
        for (String invalid : List.of(yaml.replace("product_owner", "unknown"),
                yaml.replace("[dev, qa]", "[qa, QA]"), yaml.replace("[dev, qa]", "[product_owner]"),
                yaml.replace("assignee: product_owner", "allowed_roles: [DEV]"), "null", "[]")) {
            mockMvc.perform(post("/api/flows/validate")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("flow_yaml", invalid))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.valid").value(false))
                    .andExpect(jsonPath("$.data.errors[0]").isString());
        }
        org.junit.jupiter.api.Assertions.assertEquals(count, workflowJpaRepository.findAllByOrderBySavedAtDesc().size());
        mockMvc.perform(post("/api/flows/validate").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unauthenticatedGetFlowsReturns401() throws Exception {
        mockMvc.perform(get("/api/flows"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void readOnlyValidationReportsYamlPositionWithoutSourceText() throws Exception {
        mockMvc.perform(post("/api/flows/validate")
                        .header("Authorization", "Bearer " + loginAsTestUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "flow_yaml", "title: Demo\n# comment\n@private-token-value"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(false))
                .andExpect(jsonPath("$.data.errors[0]").value("Invalid flow_yaml: line 3, column 1"));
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
    void productPipelineFlowsReturnOnlySimpleRuntimeCompatibleFlowsWithoutEnvRequirements() throws Exception {
        String token = loginAsTestUser();
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String simpleFlowId = "po-simple-" + suffix;
        String multirepoFlowId = "po-multi-" + suffix;
        String envFlowId = "po-env-" + suffix;
        String wrongAgentFlowId = "po-claude-" + suffix;
        String runtimeAgent = settingsService.getRuntimeSettings().codingAgent();
        String wrongAgent = "claude".equals(runtimeAgent) ? "qwen" : "claude";
        workflowJpaRepository.save(flowVersion(simpleFlowId, false, runtimeAgent, null, FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE));
        workflowJpaRepository.save(flowVersion(multirepoFlowId, true, runtimeAgent, null, FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE));
        workflowJpaRepository.save(flowVersion(envFlowId, false, runtimeAgent, "Use ${env.ticket}.", FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE));
        workflowJpaRepository.save(flowVersion(wrongAgentFlowId, false, wrongAgent, null, FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE));

        mockMvc.perform(get("/api/product-pipeline/flows")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.flow_id == '%s')]".formatted(simpleFlowId)).exists())
                .andExpect(jsonPath("$.data[?(@.flow_id == '%s')]".formatted(multirepoFlowId)).doesNotExist())
                .andExpect(jsonPath("$.data[?(@.flow_id == '%s')]".formatted(envFlowId)).doesNotExist())
                .andExpect(jsonPath("$.data[?(@.flow_id == '%s')]".formatted(wrongAgentFlowId)).doesNotExist());
    }

    @Test
    void getFlowByIdReturns404WhenMissing() throws Exception {
        String token = loginAsTestUser();

        mockMvc.perform(get("/api/flows/nonexistent-flow-xyz")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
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
                .andExpect(jsonPath("$.data.version").isString())
                .andExpect(jsonPath("$.data.multirepository").value(false));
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

    @ParameterizedTest
    @CsvSource({"title,255,x,256", "description,1024,x,1025", "title,255,💡,128"})
    void oversizedFlowMetadataReturnsReadableValidationError(String field, int limit, String symbol, int count) throws Exception {
        String token = loginAsTestUser();
        String flowId = "flow-ctrl-long-" + UUID.randomUUID();
        String yaml = minimalFlowYaml(flowId).replaceFirst("(?m)^" + field + ":.*$",
                field + ": " + symbol.repeat(count));
        String reason = "flow_yaml." + field + " must be at most " + limit + " characters";

        mockMvc.perform(post("/api/flows/{flowId}/save", flowId)
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "flow_id", flowId, "flow_yaml", yaml, "resource_version", 0,
                                "coding_agent", "stub", "platform_code", "BACK", "scope", "organization"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value(reason));

        mockMvc.perform(post("/api/flows/validate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("flow_yaml", yaml))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(false))
                .andExpect(jsonPath("$.data.errors[0]").value(reason));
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

    @Test
    void saveFlowReturnsAllValidationErrorsInDetails() throws Exception {
        String token = loginAsTestUser();
        String flowId = "flow-ctrl-broken-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);

        var bodyMap = new java.util.HashMap<String, Object>();
        bodyMap.put("flow_id", flowId);
        bodyMap.put("flow_yaml", brokenFlowYaml(flowId));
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
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value("Terminal node cannot have transitions: orphan"))
                .andExpect(jsonPath("$.error.details.errors").isArray())
                .andExpect(jsonPath("$.error.details.errors.length()").value(2))
                .andExpect(jsonPath("$.error.details.errors[0]").value("Terminal node cannot have transitions: orphan"))
                .andExpect(jsonPath("$.error.details.errors[1]").value("Unreachable node: orphan"));
    }

    private String brokenFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Broken Flow
                description: Multi-error validation fixture
                status: draft
                start_node_id: start
                failure_node_id: done

                nodes:
                  - id: start
                    title: Start
                    type: ai
                    routing_type: static
                    instruction: Do work.
                    execution_context: []
                    on_success: { transition: done }
                  - id: orphan
                    title: Orphan
                    type: terminal
                    execution_context: []
                    on_success: { transition: done }
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """.formatted(flowId, flowId);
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

    private FlowVersion flowVersion(
            String flowId,
            boolean multirepository,
            String codingAgent,
            String aiInstruction,
            FlowStatus status,
            FlowLifecycleStatus lifecycleStatus
    ) {
        return FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId(flowId)
                .version("1.0")
                .canonicalName(flowId + "@1.0")
                .status(status)
                .title("PO Flow " + flowId)
                .description("Product owner flow test")
                .startNodeId("ai")
                .codingAgent(codingAgent)
                .flowYaml(productFlowYaml(flowId, multirepository, aiInstruction))
                .lifecycleStatus(lifecycleStatus)
                .savedBy("test")
                .savedAt(Instant.now())
                .build();
    }

    private String productFlowYaml(String flowId, boolean multirepository, String aiInstruction) {
        String instruction = aiInstruction == null ? "Do product work." : aiInstruction;
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Product Flow
                description: Product pipeline flow controller test
                status: published
                start_node_id: ai
                failure_node_id: done
                multirepository: %s
                fail_on_missing_declared_output: false
                fail_on_missing_expected_mutation: false

                nodes:
                  - id: ai
                    title: AI
                    type: ai
                    routing_type: static
                    instruction: |
                      %s
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, multirepository, instruction);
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
