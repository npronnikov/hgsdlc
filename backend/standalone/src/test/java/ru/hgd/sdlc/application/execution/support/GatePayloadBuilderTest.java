package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactKind;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class GatePayloadBuilderTest {

    @TempDir
    Path tempDir;

    @Test
    void perAttemptGateInputReadsCurrentProjectBytesFromActiveVersion() throws Exception {
        Path file = tempDir.resolve("report.md");
        Files.writeString(file, "current B");
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).checkpointMode("PER_ATTEMPT").build();
        ActiveArtifactVersionResolver active = Mockito.mock(ActiveArtifactVersionResolver.class);
        ArtifactVersionEntity version = ArtifactVersionEntity.builder().id(UUID.randomUUID())
                .path(file.toString()).scope(ArtifactScope.PROJECT).kind(ArtifactKind.PRODUCED)
                .checksum("checksum-of-old-A").build();
        Mockito.when(active.latestActiveByKey(run.getId(), "report")).thenReturn(Optional.of(version));
        GatePayloadBuilder builder = gateBuilder(active, new DefaultWorkspaceAdapter(), run);
        NodeModel node = NodeModel.builder().id("gate").type("human_approval").inputArtifact("report").build();
        run.setLaunchParamsJson("{\"human_approval_contract\":\"role_review_v1\"}");

        String payload = builder.buildGatePayload(run, node, NodeExecutionEntity.builder().id(UUID.randomUUID()).build());
        Map<String, Object> parsed = new ObjectMapper().readValue(payload, new TypeReference<>() {});

        Assertions.assertEquals("current B", parsed.get("input_artifact_content"));
        Assertions.assertEquals(version.getId().toString(), parsed.get("input_artifact_version_id"));
    }

    @Test
    void perAttemptGateInputFailsWhenNoActiveVersionExists() {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).checkpointMode("PER_ATTEMPT")
                .launchParamsJson("{\"human_approval_contract\":\"role_review_v1\"}").build();
        GatePayloadBuilder builder = gateBuilder(Mockito.mock(ActiveArtifactVersionResolver.class),
                new DefaultWorkspaceAdapter(), run);
        NodeModel node = NodeModel.builder().id("gate").type("human_approval").inputArtifact("report").build();

        NodeFailureException error = Assertions.assertThrows(NodeFailureException.class,
                () -> builder.buildGatePayload(run, node, NodeExecutionEntity.builder().id(UUID.randomUUID()).build()));
        Assertions.assertEquals("MISSING_EXECUTION_CONTEXT", error.getErrorCode());
    }

    @Test
    void perAttemptGateRequiredArtifactRefFailsWhenProducerIsExcluded() {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).checkpointMode("PER_ATTEMPT")
                .launchParamsJson("{\"human_approval_contract\":\"role_review_v1\"}").build();
        GatePayloadBuilder builder = gateBuilder(Mockito.mock(ActiveArtifactVersionResolver.class),
                new DefaultWorkspaceAdapter(), run);
        NodeModel node = NodeModel.builder().id("gate").type("human_approval")
                .executionContext(List.of(ExecutionContextEntry.builder().type("artifact_ref")
                        .nodeId("producer").scope("project").path("report.md").required(true).build()))
                .build();

        NodeFailureException error = Assertions.assertThrows(NodeFailureException.class,
                () -> builder.buildGatePayload(run, node, NodeExecutionEntity.builder().id(UUID.randomUUID()).build()));
        Assertions.assertEquals("MISSING_EXECUTION_CONTEXT", error.getErrorCode());
    }

    @Test
    void approvalContextPreservesReferenceOrderRequiredFlagAndResolvedAttempt() throws Exception {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).workspaceRoot(tempDir.toString())
                .launchParamsJson("{\"human_approval_contract\":\"role_review_v1\"}").build();
        var workspace = new DefaultWorkspaceAdapter();
        var fs = new WorkspaceFs(workspace);
        var paths = new RunWorkspacePaths(Mockito.mock(WorkspaceRootProvider.class), fs);
        var executions = Mockito.mock(ExecutionNodeExecutionRepository.class);
        var resolver = new ArtifactPathResolver(paths, fs, executions, workspace,
                Mockito.mock(ExecutionArtifactVersionRepository.class), new ProjectWorkspacePathResolver(paths));
        var source = NodeExecutionEntity.builder().nodeId("final").attemptNo(2).build();
        Mockito.when(executions.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                run.getId(), "final", NodeExecutionStatus.SUCCEEDED)).thenReturn(Optional.of(source));
        Path report = tempDir.resolve(".hgsdlc/nodes/final/attempt-2/docs/report.md");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "ready");
        Files.createDirectories(tempDir.resolve("main"));
        Files.writeString(tempDir.resolve("main/report.md"), "project");
        var node = NodeModel.builder().id("review").type("human_approval")
                .executionContext(List.of(
                        ExecutionContextEntry.builder().type("artifact_ref").scope("project")
                                .path("report.md").required(false).build(),
                        ExecutionContextEntry.builder().type("artifact_ref").scope("run").nodeId("final")
                                .path("docs/report.md").required(true).build()))
                .build();

        var builder = gateBuilder(null, workspace, run, resolver, paths);
        var payload = builder.buildGatePayload(run, node, NodeExecutionEntity.builder().nodeId("review").build());
        var refs = new ObjectMapper().readTree(payload).path("execution_context_artifacts");

        Assertions.assertEquals(2, refs.size());
        Assertions.assertEquals("project", refs.get(0).path("scope").asText());
        Assertions.assertTrue(refs.get(0).path("required").isBoolean());
        Assertions.assertFalse(refs.get(0).path("required").asBoolean());
        Assertions.assertEquals("run", refs.get(1).path("scope").asText());
        Assertions.assertTrue(refs.get(1).path("required").asBoolean());
        Assertions.assertEquals(".hgsdlc/nodes/final/attempt-2/docs/report.md", refs.get(1).path("workspace_path").asText());
        Assertions.assertEquals(report.toString(), refs.get(1).path("path").asText());
        Assertions.assertEquals("ready", refs.get(1).path("content").asText());
    }

    private GatePayloadBuilder gateBuilder(ActiveArtifactVersionResolver active, WorkspacePort workspacePort,
            RunEntity run) {
        return gateBuilder(active, workspacePort, run, Mockito.mock(ArtifactPathResolver.class),
                Mockito.mock(RunWorkspacePaths.class));
    }

    private GatePayloadBuilder gateBuilder(ActiveArtifactVersionResolver active, WorkspacePort workspacePort,
            RunEntity run, ArtifactPathResolver resolver, RunWorkspacePaths paths) {
        GitReviewService reviews = Mockito.mock(GitReviewService.class);
        Mockito.when(reviews.captureReviewBaseHeadShas(run)).thenReturn(Map.of("main", "sha"));
        Mockito.when(reviews.primaryRepositoryAlias(run)).thenReturn("main");
        Mockito.when(reviews.listGitChanges(run)).thenReturn(List.of());
        RunScopeSnapshotService snapshots = Mockito.mock(RunScopeSnapshotService.class);
        Mockito.when(snapshots.listRunScopeChanges(Mockito.eq(run), Mockito.any())).thenReturn(List.of());
        return new GatePayloadBuilder(Mockito.mock(HumanInputArtifactResolver.class),
                resolver, workspacePort, Mockito.mock(WorkspaceFs.class), paths, new JsonPayloads(new ObjectMapper()),
                Mockito.mock(ExecutionArtifactVersionRepository.class), reviews, Mockito.mock(AuditTxService.class),
                snapshots, new HumanApprovalContract(new JsonPayloads(new ObjectMapper())), active);
    }

    @Test
    void gatePayloadPersistsReviewBaseHeadForEveryRepository() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        GitReviewService gitReviewService = Mockito.mock(GitReviewService.class);
        RunScopeSnapshotService runScopeSnapshotService = Mockito.mock(RunScopeSnapshotService.class);
        GatePayloadBuilder builder = new GatePayloadBuilder(
                Mockito.mock(HumanInputArtifactResolver.class),
                Mockito.mock(ArtifactPathResolver.class),
                Mockito.mock(WorkspacePort.class),
                Mockito.mock(WorkspaceFs.class),
                Mockito.mock(RunWorkspacePaths.class),
                new JsonPayloads(objectMapper),
                Mockito.mock(ExecutionArtifactVersionRepository.class),
                gitReviewService,
                Mockito.mock(AuditTxService.class),
                runScopeSnapshotService
        , new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())));
        RunEntity run = RunEntity.builder().id(UUID.randomUUID())
                .launchParamsJson("{\"human_approval_contract\":\"role_review_v1\"}").build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .runId(run.getId())
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .type("human_approval")
                .build();
        Map<String, String> reviewBaseHeadShas = new LinkedHashMap<>();
        reviewBaseHeadShas.put("frontend", "review-front");
        reviewBaseHeadShas.put("main", "review-main");
        Mockito.when(gitReviewService.captureReviewBaseHeadShas(run)).thenReturn(reviewBaseHeadShas);
        Mockito.when(gitReviewService.primaryRepositoryAlias(run)).thenReturn("main");
        Mockito.when(gitReviewService.listGitChanges(run)).thenReturn(List.of());
        Mockito.when(runScopeSnapshotService.listRunScopeChanges(run, execution)).thenReturn(List.of());

        String payloadJson = builder.buildGatePayload(run, node, execution);
        Map<String, Object> payload = objectMapper.readValue(payloadJson, new TypeReference<>() {});

        Assertions.assertEquals(reviewBaseHeadShas, payload.get("review_base_head_shas"));
        Assertions.assertEquals("review-main", payload.get("review_base_head_sha"));
    }

    @Test
    void humanInputRunScopeArtifactWorkspacePathStaysRunRootRelativeInContainerLayout() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(settingsService, workspaceFs);
        ExecutionArtifactVersionRepository artifactVersionRepository =
                Mockito.mock(ExecutionArtifactVersionRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository =
                Mockito.mock(ExecutionNodeExecutionRepository.class);
        ProjectWorkspacePathResolver projectWorkspacePathResolver =
                new ProjectWorkspacePathResolver(runWorkspacePaths);
        ArtifactPathResolver artifactPathResolver = new ArtifactPathResolver(
                runWorkspacePaths,
                workspaceFs,
                nodeExecutionRepository,
                workspacePort,
                artifactVersionRepository,
                projectWorkspacePathResolver
        );
        HumanInputArtifactResolver humanInputArtifactResolver = new HumanInputArtifactResolver(
                artifactPathResolver,
                runWorkspacePaths,
                artifactVersionRepository,
                workspacePort,
                objectMapper
        );
        GitReviewService gitReviewService = Mockito.mock(GitReviewService.class);
        AuditTxService auditTxService = Mockito.mock(AuditTxService.class);
        RunScopeSnapshotService runScopeSnapshotService = Mockito.mock(RunScopeSnapshotService.class);
        GatePayloadBuilder builder = new GatePayloadBuilder(
                humanInputArtifactResolver,
                artifactPathResolver,
                workspacePort,
                workspaceFs,
                runWorkspacePaths,
                new JsonPayloads(objectMapper),
                artifactVersionRepository,
                gitReviewService,
                auditTxService,
                runScopeSnapshotService
        , new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())));

        UUID runId = UUID.randomUUID();
        Path runRoot = tempDir.resolve("run-1");
        Files.createDirectories(runRoot.resolve("main/.git"));
        Path projectFile = runRoot.resolve("main/questions.md");
        Files.writeString(projectFile, "checkout questions\n");
        Files.createDirectories(runRoot.resolve(".hgsdlc/nodes/ai-clarifying-questions/attempt-1"));
        Path sourceFile = runRoot.resolve(".hgsdlc/nodes/ai-clarifying-questions/attempt-1/questions.md");
        Path gateFile = runRoot.resolve(".hgsdlc/nodes/human-answer-questions/attempt-1/questions.md");
        Files.writeString(sourceFile, "questions\n");

        NodeModel sourceNode = NodeModel.builder()
                .id("ai-clarifying-questions")
                .type("ai")
                .producedArtifacts(List.of(PathRequirement.builder()
                        .scope("run")
                        .path("questions.md")
                        .required(true)
                        .build()))
                .build();
        NodeModel humanInputNode = NodeModel.builder()
                .id("human-answer-questions")
                .type("human_input")
                .executionContext(List.of(ExecutionContextEntry.builder()
                        .type("artifact_ref")
                        .nodeId("ai-clarifying-questions")
                        .path("questions.md")
                        .scope("run")
                        .required(true)
                        .modifiable(true)
                        .transferMode("by_ref")
                        .build()))
                .build();
        FlowModel flow = FlowModel.builder().nodes(List.of(sourceNode, humanInputNode)).build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(runRoot.toString())
                .flowSnapshotJson(objectMapper.writeValueAsString(flow))
                .build();
        NodeExecutionEntity sourceExecution = NodeExecutionEntity.builder()
                .runId(runId)
                .nodeId("ai-clarifying-questions")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .build();
        NodeExecutionEntity gateExecution = NodeExecutionEntity.builder()
                .runId(runId)
                .nodeId("human-answer-questions")
                .nodeKind("human_input")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();

        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId,
                        "ai-clarifying-questions",
                        NodeExecutionStatus.SUCCEEDED
                ))
                .thenReturn(Optional.of(sourceExecution));
        ArtifactVersionEntity sourceVersion = ArtifactVersionEntity.builder()
                .id(UUID.randomUUID()).runId(runId).nodeId(sourceNode.getId())
                .path(sourceFile.toString()).scope(ArtifactScope.RUN).kind(ArtifactKind.PRODUCED)
                .checksum(ChecksumUtil.sha256("questions\n")).build();
        Mockito.when(artifactVersionRepository.findByRunIdAndNodeIdAndArtifactKey(
                        runId,
                        "ai-clarifying-questions",
                        "questions"
                ))
                .thenReturn(Optional.of(sourceVersion));
        Mockito.when(gitReviewService.listGitChanges(run)).thenReturn(List.of());
        Mockito.when(runScopeSnapshotService.listRunScopeChanges(run, gateExecution))
                .thenReturn(List.<RunScopeChangeEntry>of());

        builder.createHumanInputOutputFiles(run, humanInputNode, gateExecution);
        String payloadJson = builder.buildOwnedGatePayload(run, humanInputNode, gateExecution);
        Map<String, Object> payload = objectMapper.readValue(payloadJson, new TypeReference<>() {});
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> artifacts = (List<Map<String, Object>>) payload.get("human_input_artifacts");

        Assertions.assertEquals(1, artifacts.size());
        Assertions.assertEquals("questions.md", artifacts.getFirst().get("path"));
        Assertions.assertEquals(
                ".hgsdlc/nodes/human-answer-questions/attempt-1/questions.md",
                artifacts.getFirst().get("workspace_path")
        );
        Assertions.assertEquals("questions\n", Files.readString(gateFile));
        Assertions.assertEquals("questions\n", artifacts.getFirst().get("content"));
        Assertions.assertEquals(ChecksumUtil.sha256("questions\n"), artifacts.getFirst().get("expected_previous_sha"));
        Assertions.assertEquals(sourceNode.getId(), artifacts.getFirst().get("source_node_id"));
        Assertions.assertEquals(sourceVersion.getId().toString(), artifacts.getFirst().get("source_artifact_version_id"));
        Assertions.assertEquals(sourceFile.toString(), artifacts.getFirst().get("source_path"));
        Assertions.assertFalse(artifacts.getFirst().containsKey("target_scope"));
        Assertions.assertFalse(artifacts.getFirst().containsKey("repository_alias"));
        Assertions.assertEquals("questions\n", Files.readString(sourceFile));
        Assertions.assertEquals("checkout questions\n", Files.readString(projectFile));
    }
}
