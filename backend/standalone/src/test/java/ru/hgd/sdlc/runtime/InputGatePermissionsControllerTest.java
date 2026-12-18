package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class InputGatePermissionsControllerTest extends RuntimeIntegrationTestBase {
    @Autowired private ExecutionNodeExecutionRepository executions;
    private GateInstanceEntity gate;
    private RunEntity run;
    private UUID teamId;
    private String allowedToken;

    @BeforeEach void setUp() throws Exception {
        resetRuntimeData();
        configureRuntime(tempDir, null);
        teamId = createTeam("input permissions " + UUID.randomUUID()).getId();
        var project = createProject("file:///unused", teamId);
        var actor = createTeamUser("input-" + UUID.randomUUID(), "password123", TeamRole.DEV, teamId);
        allowedToken = login(actor.getUsername(), "password123");
        run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("input@1.0").currentNodeId("input")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"input","type":"human_input","allowed_roles":["DEV"],
                        "on_submit":{"transition":"done"},"on_rework":{"transition":"done"}},
                        {"id":"done","type":"terminal"}]}
                        """)
                .status(RunStatus.WAITING_GATE).featureRequest("input permissions")
                .createdBy(actor.getUsername()).createdAt(Instant.now()).build());
        var execution = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("input").nodeKind("human_input").status(NodeExecutionStatus.WAITING_GATE)
                .attemptNo(1).currentLine(true).startedAt(Instant.now()).build());
        gate = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(execution.getId()).nodeId("input").gateKind(GateKind.HUMAN_INPUT)
                .assigneeRole("DEV").status(GateStatus.AWAITING_INPUT).openedAt(Instant.now())
                .payloadJson("{\"human_input_artifacts\":[]}").build());
    }

    @ParameterizedTest
    @EnumSource(value = GateStatus.class, names = {"AWAITING_INPUT", "FAILED_VALIDATION"})
    void liveInputPermissionsWorkWithoutWorkspace(GateStatus phase) throws Exception {
        gate.setStatus(phase); gate = gateInstanceRepository.save(gate);
        assertFalse(Files.exists(Path.of(run.getWorkspaceRoot())));
        mockMvc.perform(get("/api/runtime/gates/{gateId}/permissions", gate.getId())
                        .header("Authorization", "Bearer " + allowedToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_id").value(gate.getId().toString()))
                .andExpect(jsonPath("$.data.run_id").value(run.getId().toString()))
                .andExpect(jsonPath("$.data.gate_kind").value("human_input"))
                .andExpect(jsonPath("$.data.phase").value(phase.name().toLowerCase()))
                .andExpect(jsonPath("$.data.gate_version").value(gate.getResourceVersion()))
                .andExpect(jsonPath("$.data.permissions.can_view_code").value(true))
                .andExpect(jsonPath("$.data.permissions.can_submit").value(true))
                .andExpect(jsonPath("$.data.permissions.can_rework").value(true));
    }

    @Test void roleMismatchDeniesCodeAndWritesAndDirectInput() throws Exception {
        var actor = createTeamUser("observer-" + UUID.randomUUID(), "password123", TeamRole.QA, teamId);
        String observer = login(actor.getUsername(), "password123");
        mockMvc.perform(get("/api/runtime/gates/{gateId}/permissions", gate.getId())
                        .header("Authorization", "Bearer " + observer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.can_view_code").value(false))
                .andExpect(jsonPath("$.data.permissions.can_submit").value(false))
                .andExpect(jsonPath("$.data.permissions.can_rework").value(false));
        mockMvc.perform(post("/api/gates/{gateId}/submit-input", gate.getId())
                        .header("Authorization", "Bearer " + observer)
                        .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expected_gate_version\":" + gate.getResourceVersion()
                                + ",\"artifacts\":[{\"artifact_key\":\"input\",\"path\":\"input.md\",\"scope\":\"run\",\"content_base64\":\"eA==\"}]}"))
                .andExpect(status().isForbidden());
    }

    @Test void closedInputIsReadableButCannotSubmitOrRework() throws Exception {
        gate.setClosedAt(Instant.now()); gate = gateInstanceRepository.save(gate);
        assertReadOnly();
    }

    @Test void nonCurrentInputIsReadableButCannotSubmitOrRework() throws Exception {
        run.setCurrentNodeId("done"); runRepository.save(run);
        assertReadOnly();
    }

    @Test void closedPhaseCannotSubmitOrRework() throws Exception {
        gate.setStatus(GateStatus.SUBMITTED); gate = gateInstanceRepository.save(gate);
        assertReadOnly();
    }

    @Test void foreignTeamCannotDiscoverRunAndInactiveActorCannotRead() throws Exception {
        var foreign = createTeam("foreign " + UUID.randomUUID());
        var actor = createTeamUser("foreign-" + UUID.randomUUID(), "password123", TeamRole.DEV, foreign.getId());
        mockMvc.perform(get("/api/runtime/gates/{gateId}/permissions", gate.getId())
                        .header("Authorization", "Bearer " + login(actor.getUsername(), "password123")))
                .andExpect(status().isNotFound());
        var allowed = userRepository.findByUsername(run.getCreatedBy()).orElseThrow();
        allowed.setEnabled(false); userRepository.save(allowed);
        mockMvc.perform(get("/api/runtime/gates/{gateId}/permissions", gate.getId())
                        .header("Authorization", "Bearer " + allowedToken))
                .andExpect(status().isUnauthorized());
    }

    @Test void approvalKeepsItsExistingReviewProjection() throws Exception {
        gate.setGateKind(GateKind.HUMAN_APPROVAL); gate = gateInstanceRepository.save(gate);
        mockMvc.perform(get("/api/runtime/gates/{gateId}/permissions", gate.getId())
                        .header("Authorization", "Bearer " + allowedToken))
                .andExpect(status().isBadRequest());
    }

    private void assertReadOnly() throws Exception {
        mockMvc.perform(get("/api/runtime/gates/{gateId}/permissions", gate.getId())
                        .header("Authorization", "Bearer " + allowedToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.can_view_code").value(true))
                .andExpect(jsonPath("$.data.permissions.can_submit").value(false))
                .andExpect(jsonPath("$.data.permissions.can_rework").value(false));
    }
}
