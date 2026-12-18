package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.support.DebugContinuationOptionsService;
import ru.hgd.sdlc.application.execution.support.DebugFlowCompatibilityService;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class DebugContinuationControllerTest extends RuntimeIntegrationTestBase {
    @MockBean private DebugFlowCompatibilityService compatibility;
    @MockBean private DebugContinuationOptionsService options;
    @MockBean private DebugWorkerEpochService workers;
    @MockBean private DebugContinuationService continuations;

    private String adminToken;
    private String memberToken;
    private RunEntity run;
    private long draftVersion;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        var remote = initGitRemoteRepoOnce();
        configureRuntime(tempDir.resolve("workspace"), remote.toUri().toString());
        Project project = createProject(remote.toUri().toString());
        var draft = createDraftFlow("debug-continuation-api", "nodes: []", "A");
        draftVersion = draft.getResourceVersion();
        run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName(draft.getCanonicalName()).flowSnapshotJson("{}")
                .debugFlowBaselineJson("{}").checkpointMode("PER_ATTEMPT")
                .launchSource(RunLaunchSource.FLOW_DEBUGGER).debugMode(true)
                .currentNodeId("A").featureRequest("test").status(RunStatus.FAILED)
                .createdBy("test").createdAt(Instant.now()).publishStatus(RunPublishStatus.PENDING).build());
        adminToken = loginAsAdmin();
        String memberName = "continuation-member-" + UUID.randomUUID();
        createTeamUser(memberName, "member-password", TeamRole.QA, Project.DEFAULT_TEAM_ID);
        memberToken = login(memberName, "member-password");
        when(workers.isQuiescent(run.getId())).thenReturn(true);
        when(compatibility.check(any(RunEntity.class), eq(draftVersion))).thenReturn(
                new DebugFlowCompatibilityService.CompatibilityResult(draftVersion, Map.of()));
        doCallRealMethod().when(continuations).currentView(any(), any());
    }

    @Test
    void optionsWithoutNodeOnlyReturnsCompatibilityAndVersions() throws Exception {
        mockMvc.perform(get("/api/runs/{runId}/debug-continuation/options", run.getId())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.compatible").value(true))
                .andExpect(jsonPath("$.data.draft_resource_version").value(draftVersion))
                .andExpect(jsonPath("$.data.run_resource_version").value(run.getResourceVersion()))
                .andExpect(jsonPath("$.data.attempts").doesNotExist());
        verify(options, never()).options(any(), anyString(), anyBoolean());
    }

    @Test
    void optionsWithNodeReturnsOnlySafeAttemptFields() throws Exception {
        UUID attemptId = UUID.randomUUID();
        when(options.options(any(RunEntity.class), eq("A"), eq(true))).thenReturn(List.of(
                new DebugContinuationOptionsService.AttemptOption(attemptId, 2,
                        NodeExecutionStatus.FAILED, Instant.parse("2026-11-05T00:00:00Z"), "abc123", true, null)));

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/debug-continuation/options", run.getId())
                        .param("node_id", "A").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attempts[0].node_execution_id").value(attemptId.toString()))
                .andExpect(jsonPath("$.data.attempts[0].attempt_no").value(2))
                .andExpect(jsonPath("$.data.attempts[0].available").value(true))
                .andReturn();
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        assertEquals(7, data.path("attempts").get(0).size());
        assertFalse(data.toString().contains("frozen_payload"));
    }

    @Test
    void incompatibleOptionsExposeChangedPathsAndPostReturnsConflict() throws Exception {
        when(compatibility.check(any(RunEntity.class), eq(draftVersion))).thenThrow(
                new ValidationException("FLOW_CHANGED_NEW_RUN_REQUIRED", List.of("nodes[0].model")));
        when(options.options(any(RunEntity.class), eq("A"), eq(true))).thenReturn(List.of(
                new DebugContinuationOptionsService.AttemptOption(UUID.randomUUID(), 1,
                        NodeExecutionStatus.FAILED, Instant.now(), "abc123", true, null)));

        mockMvc.perform(get("/api/runs/{runId}/debug-continuation/options", run.getId())
                        .param("node_id", "A")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.compatible").value(false))
                .andExpect(jsonPath("$.data.reason").value("FLOW_CHANGED_NEW_RUN_REQUIRED"))
                .andExpect(jsonPath("$.data.changed_paths[0]").value("nodes[0].model"))
                .andExpect(jsonPath("$.data.attempts[0].available").value(false))
                .andExpect(jsonPath("$.data.attempts[0].reason").value("FLOW_CHANGED_NEW_RUN_REQUIRED"));

        when(continuations.continueRun(eq(run.getId()), anyString(), any(), eq(draftVersion),
                eq(run.getResourceVersion()), any(), eq("Bearer " + adminToken))).thenThrow(new ValidationException("FLOW_CHANGED_NEW_RUN_REQUIRED"));
        postContinuation(Map.of("checkpoint_node_execution_id", UUID.randomUUID(),
                "expected_draft_resource_version", draftVersion,
                "expected_run_resource_version", run.getResourceVersion()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.message").value("FLOW_CHANGED_NEW_RUN_REQUIRED"));
    }

    @Test
    void referenceValidationErrorDoesNotExposeUserSuppliedValueAsChangedPath() throws Exception {
        String secret = "private-ref-do-not-echo";
        when(compatibility.check(any(RunEntity.class), eq(draftVersion))).thenThrow(
                new ValidationException("Invalid skill ref: " + secret, List.of(secret)));

        MvcResult result = mockMvc.perform(get("/api/runs/{runId}/debug-continuation/options", run.getId())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.compatible").value(false))
                .andExpect(jsonPath("$.data.reason").value("FLOW_COMPATIBILITY_CHECK_FAILED"))
                .andExpect(jsonPath("$.data.changed_paths").isEmpty())
                .andReturn();
        assertFalse(result.getResponse().getContentAsString().contains(secret));
    }

    @Test
    void postMapsRunCheckpointAndWorkspaceConflictsWithoutLeakingPaths() throws Exception {
        Map<String, Object> body = Map.of("checkpoint_node_execution_id", UUID.randomUUID(),
                "expected_draft_resource_version", draftVersion,
                "expected_run_resource_version", run.getResourceVersion());
        when(continuations.continueRun(eq(run.getId()), anyString(), any(), anyLong(), anyLong(), any(), eq("Bearer " + adminToken)))
                .thenThrow(new ConflictException("RUN_VERSION_CHANGED"))
                .thenThrow(new ConflictException("Frozen checkpoint execution changed"))
                .thenThrow(new ConflictException("WORKSPACE_MISSING: /secret/workspace"))
                .thenThrow(new ConflictException("WORKER_ACTIVE"))
                .thenThrow(new ConflictException("PUBLISH_ALREADY_STARTED"));
        for (String reason : List.of("RUN_VERSION_CHANGED", "CHECKPOINT_INVALID", "WORKSPACE_MISSING",
                "WORKER_ACTIVE", "PUBLISH_ALREADY_STARTED")) {
            postContinuation(body).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.message").value(reason));
        }
    }

    @Test
    void retryAndRecoverRequireContinuationForDebugRun() throws Exception {
        for (String action : List.of("retry", "recover")) {
            var stopped = runRepository.findById(run.getId()).orElseThrow();
            var statusBefore = "retry".equals(action) ? RunStatus.FAILED : RunStatus.CRASHED;
            stopped.setStatus(statusBefore);
            runRepository.save(stopped);
            mockMvc.perform(post("/api/runs/{runId}/" + action, run.getId())
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.message").value("DEBUG_CONTINUATION_REQUIRED"));
            assertEquals(statusBefore, runRepository.findStatusById(run.getId()).orElseThrow());
        }
    }

    @Test
    void postRejectsStaleVersionsAndUnexpectedPayloadFields() throws Exception {
        when(continuations.continueRun(eq(run.getId()), anyString(), any(), anyLong(), anyLong(), any(), eq("Bearer " + adminToken)))
                .thenThrow(new ValidationException("FLOW_DRAFT_VERSION_CHANGED"));
        postContinuation(Map.of("checkpoint_node_execution_id", UUID.randomUUID(),
                "expected_draft_resource_version", draftVersion + 1,
                "expected_run_resource_version", run.getResourceVersion()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.message").value("FLOW_DRAFT_VERSION_CHANGED"));

        postContinuation(Map.of("checkpoint_node_execution_id", UUID.randomUUID(),
                "expected_draft_resource_version", draftVersion,
                "expected_run_resource_version", run.getResourceVersion(),
                "yaml", "secret: do-not-echo"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void currentAndRetryExposeOperationStateWithoutFrozenPayload() throws Exception {
        UUID operationId = UUID.randomUUID();
        UUID checkpointId = UUID.randomUUID();
        DebugContinuationEntity operation = DebugContinuationEntity.builder().id(operationId)
                .runId(run.getId()).checkpointNodeExecutionId(checkpointId)
                .status(DebugContinuationStatus.NEEDS_RESTORE).failureCode("WORKSPACE_MISSING")
                .frozenPayloadJson("secret: do-not-echo").build();
        when(continuations.current(eq(run.getId()), any())).thenReturn(operation);
        when(continuations.retryRestore(eq(run.getId()), eq(operationId), any(), eq("Bearer " + adminToken)))
                .thenReturn(DebugContinuationOperation.from(operation));

        MvcResult current = mockMvc.perform(get("/api/runs/{runId}/debug-continuations/current", run.getId())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operation_id").value(operationId.toString()))
                .andExpect(jsonPath("$.data.status").value("NEEDS_RESTORE"))
                .andExpect(jsonPath("$.data.error").value("WORKSPACE_MISSING"))
                .andReturn();
        assertFalse(current.getResponse().getContentAsString().contains("do-not-echo"));
        assertFalse(current.getResponse().getContentAsString().contains("frozen_payload"));

        mockMvc.perform(post("/api/runs/{runId}/debug-continuations/{operationId}/retry", run.getId(), operationId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.checkpoint_node_execution_id").value(checkpointId.toString()));
    }

    @Test
    void pendingOwnerDispatchIsVisibleAfterReloadAndRetryUsesCommittedOperation() throws Exception {
        UUID operationId = UUID.randomUUID();
        DebugContinuationEntity operation = DebugContinuationEntity.builder().id(operationId)
                .runId(run.getId()).checkpointNodeExecutionId(UUID.randomUUID())
                .status(DebugContinuationStatus.NEEDS_DISPATCH)
                .frozenPayloadJson("secret: do-not-echo").build();
        when(continuations.current(eq(run.getId()), any())).thenReturn(operation);
        when(continuations.retryRestore(eq(run.getId()), eq(operationId), any(), eq("Bearer " + adminToken)))
                .thenReturn(DebugContinuationOperation.from(operation));

        mockMvc.perform(get("/api/runs/{runId}/debug-continuations/current", run.getId())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("NEEDS_DISPATCH"))
                .andExpect(jsonPath("$.data.error").doesNotExist());
        mockMvc.perform(post("/api/runs/{runId}/debug-continuations/{operationId}/retry", run.getId(), operationId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operation_id").value(operationId.toString()));
        verify(continuations).retryRestore(eq(run.getId()), eq(operationId), any(), eq("Bearer " + adminToken));
    }

    @Test
    void unknownRunAndMemberWithoutCatalogEditAreRejected() throws Exception {
        mockMvc.perform(get("/api/runs/{runId}/debug-continuation/options", UUID.randomUUID())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/runs/{runId}/debug-continuation/options", run.getId())
                        .header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isForbidden());
        postContinuation(Map.of("checkpoint_node_execution_id", UUID.randomUUID(),
                "expected_draft_resource_version", draftVersion,
                "expected_run_resource_version", run.getResourceVersion()), memberToken)
                .andExpect(status().isForbidden());
    }

    private org.springframework.test.web.servlet.ResultActions postContinuation(Map<String, Object> body) throws Exception {
        return postContinuation(body, adminToken);
    }

    private org.springframework.test.web.servlet.ResultActions postContinuation(Map<String, Object> body,
            String bearer) throws Exception {
        return mockMvc.perform(post("/api/runs/{runId}/debug-continuations", run.getId())
                .header("Authorization", "Bearer " + bearer)
                .header("Idempotency-Key", "request-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }
}
