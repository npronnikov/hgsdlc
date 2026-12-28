package ru.hgd.sdlc.application.execution.support;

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
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class GateSubmissionValidatorTest {

    @TempDir
    Path tempDir;

    @Test
    void runScopeHumanInputSubmissionResolvesAttemptDirectlyInMultirepoRun() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(Mockito.mock(WorkspaceRootProvider.class), workspaceFs);
        ExecutionArtifactVersionRepository artifactVersionRepository =
                Mockito.mock(ExecutionArtifactVersionRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository =
                Mockito.mock(ExecutionNodeExecutionRepository.class);
        AuditTxService auditTxService = Mockito.mock(AuditTxService.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        ProjectWorkspacePathResolver projectWorkspacePathResolver =
                new ProjectWorkspacePathResolver(runWorkspacePaths, runRepositoryWorkspaceService);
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
        GateSubmissionValidator validator = new GateSubmissionValidator(
                workspacePort,
                workspaceFs,
                artifactPathResolver,
                humanInputArtifactResolver,
                auditTxService
        );

        UUID runId = UUID.randomUUID();
        Path runRoot = tempDir.resolve("run-1");
        Files.createDirectories(runRoot.resolve("main/.git"));
        Files.createDirectories(runRoot.resolve("api/.git"));
        Files.writeString(runRoot.resolve("main/questions.md"), "main checkout\n");
        Files.writeString(runRoot.resolve("api/questions.md"), "api checkout\n");
        Files.createDirectories(runRoot.resolve(".hgsdlc/nodes/ai-clarifying-questions/attempt-1"));
        Path sourceFile = runRoot.resolve(".hgsdlc/nodes/ai-clarifying-questions/attempt-1/questions.md");
        Files.writeString(sourceFile, "questions\n");
        Files.createDirectories(runRoot.resolve(".hgsdlc/nodes/human-answer-questions/attempt-1"));
        Path gateOutput = runRoot.resolve(".hgsdlc/nodes/human-answer-questions/attempt-1/questions.md");
        Files.writeString(gateOutput, "questions\n");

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
        NodeExecutionEntity sourceExecution = nodeExecution(
                runId,
                "ai-clarifying-questions",
                "ai",
                NodeExecutionStatus.SUCCEEDED
        );
        NodeExecutionEntity gateExecution = nodeExecution(
                runId,
                "human-answer-questions",
                "human_input",
                NodeExecutionStatus.RUNNING
        );

        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(
                repository(runId, "main", runRoot.resolve("main")),
                repository(runId, "api", runRoot.resolve("api"))
        ));
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId,
                        "ai-clarifying-questions",
                        NodeExecutionStatus.SUCCEEDED
                ))
                .thenReturn(Optional.of(sourceExecution));
        Mockito.when(artifactVersionRepository.findByRunIdAndNodeIdAndArtifactKey(
                        runId,
                        "ai-clarifying-questions",
                        "questions"
                ))
                .thenReturn(Optional.empty());

        List<String> validationErrors = validator.applyAndValidateHumanInputSubmission(
                run,
                humanInputNode,
                gateExecution,
                List.of(new SubmittedArtifact(
                        "questions",
                        "questions.md",
                        "run",
                        Base64.getEncoder().encodeToString("answered\n".getBytes(StandardCharsets.UTF_8))
                ))
        );

        Assertions.assertTrue(validationErrors.isEmpty());
        Assertions.assertEquals("answered\n", Files.readString(gateOutput));
        Assertions.assertEquals("questions\n", Files.readString(sourceFile));
        Assertions.assertEquals("main checkout\n", Files.readString(runRoot.resolve("main/questions.md")));
        Assertions.assertEquals("api checkout\n", Files.readString(runRoot.resolve("api/questions.md")));
        Mockito.verify(runRepositoryWorkspaceService, Mockito.never()).repositoriesForRun(run);
    }

    private NodeExecutionEntity nodeExecution(
            UUID runId,
            String nodeId,
            String nodeKind,
            NodeExecutionStatus status
    ) {
        return NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .nodeKind(nodeKind)
                .attemptNo(1)
                .status(status)
                .startedAt(Instant.now())
                .build();
    }

    private RunRepositoryWorkspace repository(UUID runId, String alias, Path root) {
        return new RunRepositoryWorkspace(
                runId,
                alias,
                root,
                "https://example.com/" + alias + ".git",
                "main",
                "codex/test",
                null
        );
    }
}
