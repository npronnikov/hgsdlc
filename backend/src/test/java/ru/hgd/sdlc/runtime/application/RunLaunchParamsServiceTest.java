package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.application.execution.service.RunLaunchParamsService;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunLaunchSnapshot;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class RunLaunchParamsServiceTest {

    private ExecutionRunRepository runRepository;
    private RunRepositoryRepository runRepositoryRepository;
    private WebhookRepository webhookRepository;
    private ProjectRepositoryRefRepository projectRepositoryRefRepository;
    private WorkflowRepository workflowRepository;
    private JsonPayloads jsonPayloads;
    private CreateRunValidator createRunValidator;
    private GateDecisionPolicyService gateDecisionPolicyService;
    private RunLaunchParamsService service;

    @BeforeEach
    void setUp() {
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        webhookRepository = Mockito.mock(WebhookRepository.class);
        projectRepositoryRefRepository = Mockito.mock(ProjectRepositoryRefRepository.class);
        workflowRepository = Mockito.mock(WorkflowRepository.class);
        jsonPayloads = new JsonPayloads(new ObjectMapper().findAndRegisterModules()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES));
        createRunValidator = Mockito.mock(CreateRunValidator.class);
        gateDecisionPolicyService = Mockito.mock(GateDecisionPolicyService.class);
        service = new RunLaunchParamsService(
                runRepository,
                runRepositoryRepository,
                webhookRepository,
                projectRepositoryRefRepository,
                workflowRepository,
                jsonPayloads,
                createRunValidator,
                gateDecisionPolicyService,
                Mockito.mock(ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository.class)
        );
    }

    @Test
    void exposesExplicitRunModelFromLaunchParamsSnapshot() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId);
        run.setLaunchParamsJson(jsonPayloads.toJson(new RunLaunchSnapshot(
                "Implement feature",
                "isolated_attempt_sessions",
                "local",
                "require_all_gates",
                false,
                Map.of(),
                List.of(),
                List.of("main"),
                "main",
                Map.of(),
                Map.of(),
                "model-a"
        )));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.lenient().when(workflowRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.empty());

        RunLaunchParams params = service.buildLaunchParams(runId);

        Assertions.assertEquals("model-a", params.runModel());
    }

    @Test
    void runModelIsNullForLegacySnapshotWithoutRunModel() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId);
        run.setLaunchParamsJson("{\"featureRequest\":\"Implement feature\",\"debugMode\":false}");
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.lenient().when(workflowRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.empty());

        RunLaunchParams params = service.buildLaunchParams(runId);

        Assertions.assertNull(params.runModel());
    }

    @Test
    void oldSnapshotIgnoresUnknownFieldsAndKeepsSnapshotValues() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId);
        run.setLaunchParamsJson("{\"featureRequest\":\"From old snapshot\",\"prCommitStrategy\":\"squash\",\"unexpectedField\":true,\"debugMode\":false}");
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        RunLaunchParams params = service.buildLaunchParams(runId);

        Assertions.assertEquals("From old snapshot", params.featureRequest());
    }

    @Test
    void runModelIsNullWhenLaunchParamsAreReconstructed() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId))
                .thenReturn(List.of(RunRepositoryEntity.builder()
                        .id(UUID.randomUUID())
                        .runId(runId)
                        .alias("main")
                        .targetBranch("main")
                        .build()));
        Mockito.when(projectRepositoryRefRepository.findByProjectIdOrderByAliasAsc(run.getProjectId()))
                .thenReturn(List.of());
        Mockito.when(webhookRepository.findRunOutboundHooks(runId)).thenReturn(List.of());
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run))
                .thenReturn(FlowModel.builder().id("my-flow").build());
        Mockito.lenient().when(createRunValidator.normalizeBranch(Mockito.anyString()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.lenient().when(workflowRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.of(FlowVersion.builder().flowId("my-flow").build()));

        RunLaunchParams params = service.buildLaunchParams(runId);

        Assertions.assertNull(params.runModel());
    }

    private RunEntity baseRun(UUID runId) {
        return RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .flowCanonicalName("my-flow@1.0")
                .targetBranch("main")
                .featureRequest("Implement feature")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .debugMode(false)
                .environmentJson("{}")
                .status(RunStatus.COMPLETED)
                .build();
    }
}
