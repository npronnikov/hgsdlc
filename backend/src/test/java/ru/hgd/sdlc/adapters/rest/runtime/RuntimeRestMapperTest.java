package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapper;
import ru.hgd.sdlc.application.execution.result.CleanupWorkspaceResult;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;
import ru.hgd.sdlc.application.execution.command.RunModelReplacementEntry;
import ru.hgd.sdlc.application.execution.command.TakeoverCompletionMode;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

class RuntimeRestMapperTest {
    private final RuntimeRestMapper mapper = new RuntimeRestMapper(new ObjectMapper());

    @Test
    void mapsExplicitReturnToGateCompletionMode() {
        RuntimeController.GateTakeoverContinueRequest request =
                new RuntimeController.GateTakeoverContinueRequest(null, null, null, null, "return_to_gate", null);

        var command = mapper.toCompleteTakeoverCommand(request);

        Assertions.assertEquals(TakeoverCompletionMode.RETURN_TO_GATE, command.completionMode());
    }

    @Test
    void mapsLegacyWithoutApprovalToReturnToGateCompletionMode() {
        RuntimeController.GateTakeoverContinueRequest request =
                new RuntimeController.GateTakeoverContinueRequest(null, null, null, null, null, true);

        var command = mapper.toCompleteTakeoverCommand(request);

        Assertions.assertEquals(TakeoverCompletionMode.RETURN_TO_GATE, command.completionMode());
    }

    @Test
    void explicitCompletionModeTakesPrecedenceOverLegacyWithoutApproval() {
        RuntimeController.GateTakeoverContinueRequest request =
                new RuntimeController.GateTakeoverContinueRequest(
                        null, null, null, null, "approve_and_continue", true
                );

        var command = mapper.toCompleteTakeoverCommand(request);

        Assertions.assertEquals(TakeoverCompletionMode.APPROVE_AND_CONTINUE, command.completionMode());
    }

    @Test
    void invalidExplicitCompletionModeDoesNotFallBackToLegacyWithoutApproval() {
        RuntimeController.GateTakeoverContinueRequest request =
                new RuntimeController.GateTakeoverContinueRequest(null, null, null, null, "invalid", true);

        ValidationException exception = Assertions.assertThrows(
                ValidationException.class,
                () -> mapper.toCompleteTakeoverCommand(request)
        );

        Assertions.assertEquals(
                "completion_mode must be one of: approve_and_continue, return_to_gate",
                exception.getMessage()
        );
    }

    @Test
    void defaultsTakeoverCompletionModeToApproval() {
        RuntimeController.GateTakeoverContinueRequest request =
                new RuntimeController.GateTakeoverContinueRequest(null, null, null, null, null, null);

        var command = mapper.toCompleteTakeoverCommand(request);

        Assertions.assertEquals(TakeoverCompletionMode.APPROVE_AND_CONTINUE, command.completionMode());
    }

    @Test
    void mapsRepositorySelectionFieldsIntoCreateRunCommand() {
        UUID projectId = UUID.randomUUID();
        RuntimeController.RunCreateRequest request = new RuntimeController.RunCreateRequest(
                projectId,
                "flow@1.0",
                "Do work",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                null,
                Map.of(),
                List.of(),
                false,
                List.of("main", "api"),
                Map.of("backend", "api"),
                "api",
                Map.of("api", "release/api")
        );

        var command = mapper.toCreateRunCommand(request, projectId, RunLaunchSource.RUN_CONSOLE);

        Assertions.assertEquals(List.of("main", "api"), command.repositoryAliases());
        Assertions.assertEquals(Map.of("backend", "api"), command.repositoryAliasMapping());
        Assertions.assertEquals("api", command.flowRepositoryAlias());
        Assertions.assertEquals(Map.of("api", "release/api"), command.repositoryBranchOverrides());
    }

    @Test
    void mapsConfirmedModelReplacementsIntoCreateRunCommand() {
        UUID projectId = UUID.randomUUID();
        List<RuntimeController.ConfirmedModelReplacementRequest> requestConfirmed = List.of(
                new RuntimeController.ConfirmedModelReplacementRequest("draft", "legacy", "model-a")
        );
        List<RunModelReplacementEntry> confirmed = List.of(
                new RunModelReplacementEntry("draft", "legacy", "model-a")
        );
        RuntimeController.RunCreateRequest request = new RuntimeController.RunCreateRequest(
                projectId,
                "flow@1.0",
                "Do work",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                null,
                Map.of(),
                List.of(),
                false,
                List.of("main"),
                Map.of(),
                null,
                Map.of(),
                "model-a",
                true,
                requestConfirmed,
                List.of()
        );

        var command = mapper.toCreateRunCommand(request, projectId, RunLaunchSource.RUN_CONSOLE);

        Assertions.assertEquals(confirmed, command.confirmedModelReplacements());
    }

    @Test
    void mapsRunModelIntoLaunchParamsResponse() {
        var params = new RunLaunchParams(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "my-flow@1.0",
                "my-flow",
                "Implement feature",
                "isolated_attempt_sessions",
                "local",
                "require_all_gates",
                null,
                false,
                Map.of(),
                List.of(),
                List.of("main"),
                "main",
                Map.of(),
                Map.of(),
                "model-a",
                List.of()
        );

        RuntimeController.RunLaunchParamsResponse response = mapper.toRunLaunchParamsResponse(params);

        Assertions.assertEquals("model-a", response.runModel());

        var legacyParams = new RunLaunchParams(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "my-flow@1.0",
                "my-flow",
                "Implement feature",
                "isolated_attempt_sessions",
                "local",
                "require_all_gates",
                null,
                false,
                Map.of(),
                List.of(),
                List.of("main"),
                "main",
                Map.of(),
                Map.of()
        );

        Assertions.assertNull(mapper.toRunLaunchParamsResponse(legacyParams).runModel());
    }

    @Test
    void hidesAcpProcessMetadataWhenCallerIsNotPlatformOperator() {
        RunEntity run = runWithAcpProcessMetadata();

        RuntimeController.RunResponse response = mapper.toRunResponse(
                run,
                null,
                null,
                null,
                List.of(),
                List.of(),
                false,
                false
        );

        Assertions.assertNull(response.acpProcessStatus());
        Assertions.assertNull(response.acpProcessStartedAt());
        Assertions.assertNull(response.acpProcessLastSeenAt());
        Assertions.assertNull(response.acpProcessCommand());
        Assertions.assertNull(response.acpProcessPid());
    }

    @Test
    void includesAcpProcessMetadataWhenCallerIsPlatformOperator() {
        RunEntity run = runWithAcpProcessMetadata();

        RuntimeController.RunResponse response = mapper.toRunResponse(
                run,
                null,
                null,
                null,
                List.of(),
                List.of(),
                true,
                false
        );

        Assertions.assertEquals("active", response.acpProcessStatus());
        Assertions.assertEquals(Instant.parse("2026-07-16T00:00:00Z"), response.acpProcessStartedAt());
        Assertions.assertEquals(Instant.parse("2026-07-16T00:00:10Z"), response.acpProcessLastSeenAt());
        Assertions.assertEquals("qwen --acp", response.acpProcessCommand());
        Assertions.assertEquals(1234L, response.acpProcessPid());
    }

    @Test
    void createRunResponseIncludesMcpWarnings() {
        RunEntity run = baseRun();
        run.setMcpSnapshotJson("""
                {"warnings":[{"node_id":"implement","mcp_ref":"github","code":"MCP_REF_NOT_FOUND","message":"missing"}]}
                """);

        RuntimeController.RunCreateResponse response = mapper.toRunCreateResponse(run);

        Assertions.assertEquals("MCP_REF_NOT_FOUND", ((List<?>) response.warnings()).stream()
                .map(item -> (Map<?, ?>) item)
                .findFirst()
                .orElseThrow()
                .get("code"));
    }

    @Test
    void runResponseIncludesMcpWarnings() {
        RunEntity run = baseRun();
        run.setMcpSnapshotJson("""
                {"warnings":[{"node_id":"implement","mcp_ref":"github","code":"MCP_REF_DISABLED","message":"disabled"}]}
                """);

        RuntimeController.RunResponse response = mapper.toRunResponse(run, null, null, null, List.of(), List.of(), false, false);

        Assertions.assertEquals("MCP_REF_DISABLED", ((List<?>) response.mcpWarnings()).stream()
                .map(item -> (Map<?, ?>) item)
                .findFirst()
                .orElseThrow()
                .get("code"));
    }

    @Test
    void runResponseIncludesRetryableNodeErrorCodes() {
        RuntimeController.RunResponse response = mapper.toRunResponse(
                baseRun(),
                null,
                null,
                null,
                List.of(),
                List.of("ACP_TIMEOUT", "AGENT_EXECUTION_FAILED"),
                false,
                false
        );


        Assertions.assertEquals(List.of("ACP_TIMEOUT", "AGENT_EXECUTION_FAILED"), response.retryableNodeErrorCodes());
    }

    @Test
    void runResponseExposesForcePublishAvailableFlag() {
        RuntimeController.RunResponse response = mapper.toRunResponse(
                baseRun(),
                null,
                null,
                null,
                List.of(),
                List.of(),
                false,
                true
        );

        Assertions.assertTrue(response.forcePublishAvailable());
    }

    @Test
    void mapsCleanupLogEntryAndDiskSpaceIntoStatusResponse() {
        UUID runId = UUID.randomUUID();
        RunWorkspaceCleanupLogEntity entry = RunWorkspaceCleanupLogEntity.builder()
                .id(UUID.randomUUID())
                .cleanedAt(Instant.parse("2026-08-16T00:00:00Z"))
                .runId(runId)
                .runStatus(RunStatus.COMPLETED)
                .sizeBytes(256L)
                .reason(WorkspaceCleanupReason.LOW_SPACE)
                .triggeredBy("admin")
                .build();

        RuntimeController.WorkspaceCleanupStatusResponse response = mapper.toWorkspaceCleanupStatusResponse(
                List.of(entry),
                new DiskSpaceInfo(512L, 1024L)
        );

        RuntimeController.WorkspaceCleanupLogEntryResponse mapped = response.log().get(0);
        Assertions.assertEquals(runId, mapped.runId());
        Assertions.assertEquals("completed", mapped.runStatus());
        Assertions.assertEquals(256L, mapped.sizeBytes());
        Assertions.assertEquals("low_space", mapped.reason());
        Assertions.assertEquals(Instant.parse("2026-08-16T00:00:00Z"), mapped.cleanedAt());
        Assertions.assertEquals("admin", mapped.triggeredBy());
        Assertions.assertEquals(512L, response.disk().freeBytes());
        Assertions.assertEquals(1024L, response.disk().totalBytes());
    }

    @Test
    void mapsCleanupRunResultIntoRunResponse() {
        RuntimeController.WorkspaceCleanupRunResponse response = mapper.toWorkspaceCleanupRunResponse(
                new CleanupWorkspaceResult(2, 4096L),
                new DiskSpaceInfo(512L, 1024L)
        );

        Assertions.assertEquals(2, response.deletedRunCount());
        Assertions.assertEquals(4096L, response.bytesFreed());
        Assertions.assertFalse(response.skipped());
        Assertions.assertEquals(512L, response.disk().freeBytes());
        Assertions.assertEquals(1024L, response.disk().totalBytes());

        RuntimeController.WorkspaceCleanupRunResponse skipped = mapper.toWorkspaceCleanupRunResponse(
                new CleanupWorkspaceResult(0, 0L, true),
                new DiskSpaceInfo(512L, 1024L)
        );

        Assertions.assertTrue(skipped.skipped());
    }

    @Test
    void runResponsesIncludeParsedModelResolutionAndLaunchSource() {
        RunEntity run = baseRun();
        run.setLaunchSource(RunLaunchSource.PRODUCT_UI);
        run.setModelResolutionJson("""
                {"version":1,"selected_model":"model-a","available_models":["model-a"],
                 "defaulted_node_ids":["draft"],"replacements":[],"confirmation":"not_required"}
                """);

        RuntimeController.RunCreateResponse created = mapper.toRunCreateResponse(run);
        RuntimeController.RunResponse detail = mapper.toRunResponse(
                run, null, null, null, List.of(), List.of(), false, false
        );

        Assertions.assertEquals("model-a", ((Map<?, ?>) created.modelResolution()).get("selected_model"));
        Assertions.assertEquals("model-a", ((Map<?, ?>) detail.modelResolution()).get("selected_model"));
        Assertions.assertEquals("product_ui", detail.launchSource());
    }

    @Test
    void legacyRunReturnsNullModelResolution() {
        RuntimeController.RunResponse detail = mapper.toRunResponse(
                baseRun(), null, null, null, List.of(), List.of(), false, false
        );

        Assertions.assertNull(detail.modelResolution());
    }

    private RunEntity runWithAcpProcessMetadata() {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .flowCanonicalName("flow@1.0")
                .status(RunStatus.RUNNING)
                .acpProcessStatus(AcpProcessStatus.ACTIVE)
                .acpProcessStartedAt(Instant.parse("2026-07-16T00:00:00Z"))
                .acpProcessLastSeenAt(Instant.parse("2026-07-16T00:00:10Z"))
                .acpProcessCommand("qwen --acp")
                .acpProcessPid(1234L)
                .build();
    }

    private RunEntity baseRun() {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .workBranch("codex/work")
                .flowCanonicalName("flow@1.0")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .publishStatus(RunPublishStatus.SKIPPED)
                .status(RunStatus.CREATED)
                .currentNodeId("implement")
                .featureRequest("Do work")
                .createdAt(Instant.parse("2026-07-21T00:00:00Z"))
                .debugMode(false)
                .build();
    }
}
