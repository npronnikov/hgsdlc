package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class CommandNodeExecutionServiceTest {

    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private NodeExecutionSupportService nodeExecutionSupportService;
    private AuditTxService auditTxService;
    private RunWorkerQueueRepository queue;
    private ProcessExecutionPort processExecutionPort;
    private SettingsRepository settings;
    private RunWorkspacePaths runWorkspacePaths;
    private RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private WorkspaceFs workspaceFs;
    private OwnedCommandNodeExecutionService service;

    @BeforeEach
    void setUp() {
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        nodeExecutionSupportService = Mockito.mock(NodeExecutionSupportService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        queue = Mockito.mock(RunWorkerQueueRepository.class);
        processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        settings = Mockito.mock(SettingsRepository.class);
        runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        workspaceFs = Mockito.mock(WorkspaceFs.class);

        service = new OwnedCommandNodeExecutionService(
                new InstructionTemplateRenderer(),
                new StepContextResolver(nodeExecutionRepository, new ObjectMapper()),
                nodeExecutionSupportService,
                auditTxService,
                new JsonPayloads(new ObjectMapper()),
                nodeExecutionRepository,
                processExecutionPort,
                settings,
                runWorkspacePaths,
                runRepositoryWorkspaceService,
                workspaceFs,
                new ObjectMapper(),
                queue,
                Mockito.mock(AcpProcessLifecyclePort.class)
        );
    }

    @Test
    void executeRendersRunFeatureRequestIntoShellCommandBeforeLaunchingProcess() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .featureRequest("Implement template rendering")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"draft","node_kind":"command"}]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("command")
                .instruction("echo ${run.feature_request}")
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "draft");

        var work = stubSharedExecutionSetup(run, node, execution);

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.when(processExecutionPort.execute(requestCaptor.capture()))
                .thenThrow(new IOException("stop after capture"));

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.invokeOwned(work, run, node, execution)
        );

        Assertions.assertEquals("COMMAND_EXECUTION_FAILED", ex.getErrorCode());
        Assertions.assertEquals(
                defaultShellCommand("echo Implement template rendering"),
                requestCaptor.getValue().command()
        );
        Assertions.assertEquals(Path.of("/tmp/run-workspace/main"), requestCaptor.getValue().workingDirectory());
    }

    @Test
    void executeRendersPreviousStepSummaryValuesIntoShellCommandBeforeLaunchingProcess() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .flowSnapshotJson("""
                        {"nodes":[
                          {"id":"prev_node","node_kind":"command"},
                          {"id":"draft","node_kind":"command"}
                        ]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("command")
                .instruction("echo ${step.prev_node.value}")
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "draft");
        NodeExecutionEntity previousExecution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("prev_node")
                .nodeKind("command")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .stepSummaryJson("""
                        {"value":"rendered-from-summary"}
                        """)
                .build();

        var work = stubSharedExecutionSetup(run, node, execution);
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId, "prev_node", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(Optional.of(previousExecution));
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId, "draft", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(Optional.empty());

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.when(processExecutionPort.execute(requestCaptor.capture()))
                .thenThrow(new IOException("stop after capture"));

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.invokeOwned(work, run, node, execution)
        );

        Assertions.assertEquals("COMMAND_EXECUTION_FAILED", ex.getErrorCode());
        Assertions.assertEquals(
                defaultShellCommand("echo rendered-from-summary"),
                requestCaptor.getValue().command()
        );
        Assertions.assertEquals(Path.of("/tmp/run-workspace/main"), requestCaptor.getValue().workingDirectory());
    }

    @Test
    void executeDoesNotCdIntoProjectRootWhenInstructionReferencesRunScope() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"draft","node_kind":"command"}]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("command")
                .instruction("cat .hgsdlc/nodes/draft/attempt-1/report.md")
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "draft");

        var work = stubSharedExecutionSetup(run, node, execution);

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.when(processExecutionPort.execute(requestCaptor.capture()))
                .thenThrow(new IOException("stop after capture"));

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.invokeOwned(work, run, node, execution)
        );

        Assertions.assertEquals("COMMAND_EXECUTION_FAILED", ex.getErrorCode());
        Assertions.assertEquals(
                defaultShellCommand("cat .hgsdlc/nodes/draft/attempt-1/report.md"),
                requestCaptor.getValue().command()
        );
        Assertions.assertEquals(Path.of("/tmp/run-workspace"), requestCaptor.getValue().workingDirectory());
    }

    @Test
    void executeUsesPrimaryRepositoryRootByAliasInsteadOfHardcodedMainSlug() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"draft","node_kind":"command"}]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("command")
                .instruction("echo seed > src/work/notes.md")
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "draft");

        var work = stubSharedExecutionSetup(run, node, execution);
        // Проект из URL репозитория fixture-repo.git: клон лежит в <runRoot>/fixture-repo,
        // а не в жёстком <runRoot>/main — рабочая директория обязана следовать alias.
        Mockito.when(runRepositoryWorkspaceService.primaryRepositoryRoot(run))
                .thenReturn(Path.of("/tmp/run-workspace/fixture-repo"));

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.when(processExecutionPort.execute(requestCaptor.capture()))
                .thenThrow(new IOException("stop after capture"));

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.invokeOwned(work, run, node, execution)
        );

        Assertions.assertEquals("COMMAND_EXECUTION_FAILED", ex.getErrorCode());
        Assertions.assertEquals(Path.of("/tmp/run-workspace/fixture-repo"), requestCaptor.getValue().workingDirectory());
    }

    @Test
    void customHandlerWithoutSessionPolicyDefaultsRevisitToNewSession() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"route-command","node_kind":"command"}]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("route-command")
                .nodeKind("command")
                .instruction("true")
                .handlers(Map.of(
                        "on_branch", HandlerConfig.builder()
                                .transition("next")
                                .keepChanges(true)
                                .build()
                ))
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "route-command");
        String stepSummaryJson = "{\"route\":\"on_branch\"}";

        var work = stubSharedExecutionSetup(run, node, execution);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(0, "", "", "stdout.log", "stderr.log"));
        Mockito.when(nodeExecutionSupportService.extractStepSummary(run, execution, ""))
                .thenReturn(stepSummaryJson);
        Mockito.when(nodeExecutionSupportService.extractStepSummaryRoute(stepSummaryJson))
                .thenReturn("on_branch");
        var output = service.invokeOwned(work, run, node, execution).orElseThrow();
        Assertions.assertEquals("on_branch", output.route());
        Assertions.assertEquals(stepSummaryJson, output.stepSummaryJson());
        var decision = service.resolveOwnedRevisit(run, node, execution, output).orElseThrow();
        Assertions.assertEquals(new RevisitDecision("route-command", "on_branch", "next", true,
                ReworkSessionPolicy.NEW_SESSION, null, null), decision);
    }

    private RunWork stubSharedExecutionSetup(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        run.setStatus(RunStatus.RUNNING);
        run.setCurrentNodeId(node.getId());
        run.setResourceVersion(7L);
        var owner = new Identity("worker-1", UUID.randomUUID());
        var work = new RunWork(run.getId(), owner.workerId(), owner.incarnationId(), run.getResourceVersion(),
                node.getId(), execution.getId());
        Mockito.when(queue.findOwnedRun(owner, run.getId())).thenReturn(Optional.of(
                new RunWorkerQueueRepository.OwnedRun(work, RunStatus.RUNNING)));
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution))
                .thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionSupportService.snapshotMutations(run, node.getExpectedMutations())).thenReturn(Map.of());
        Mockito.when(nodeExecutionSupportService.snapshotGlobProducedArtifacts(run, execution, node.getProducedArtifacts()))
                .thenReturn(Map.of());
        Mockito.when(nodeExecutionSupportService.snapshotExplicitProducedArtifacts(run, execution, node.getProducedArtifacts()))
                .thenReturn(Map.of());
        Mockito.when(settings.findById(WorkerExecutionSettings.AI_TIMEOUT_SECONDS_KEY))
                .thenReturn(java.util.Optional.of(SystemSetting.builder().settingValue("30").build()));
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(Path.of("/tmp/node-execution"));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run-workspace"));
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(Path.of("/tmp/run-workspace"));
        Mockito.when(runRepositoryWorkspaceService.primaryRepositoryRoot(run)).thenReturn(Path.of("/tmp/run-workspace/main"));
        return work;
    }

    private NodeExecutionEntity commandExecution(UUID runId, String nodeId) {
        return NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .nodeKind("command")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
    }

    private List<String> defaultShellCommand(String instruction) {
        return List.of("bash", "-lc", instruction);
    }
}
