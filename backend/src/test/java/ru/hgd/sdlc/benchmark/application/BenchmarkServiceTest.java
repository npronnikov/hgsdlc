package ru.hgd.sdlc.benchmark.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.core.task.TaskExecutor;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.domain.benchmark.BenchmarkCaseEntity;
import ru.hgd.sdlc.domain.benchmark.BenchmarkStatus;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;
import ru.hgd.sdlc.domain.benchmark.ArtifactType;
import ru.hgd.sdlc.application.benchmark.BenchmarkDiffService;
import ru.hgd.sdlc.application.benchmark.BenchmarkService;
import ru.hgd.sdlc.application.benchmark.port.out.BenchmarkRepository;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.service.GateDecisionService;
import ru.hgd.sdlc.application.execution.service.RunLifecycleService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;

class BenchmarkServiceTest {

    @Test
    void createCaseRejectsRuleArtifactType() {
        BenchmarkRepository benchmarkRepository = Mockito.mock(BenchmarkRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
        ExecutionRunRepository runtimeRunRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RunLifecycleService runLifecycleService = Mockito.mock(RunLifecycleService.class);
        GateDecisionService gateDecisionService = Mockito.mock(GateDecisionService.class);
        ExecutionCommandUseCase runtimeCommandService = Mockito.mock(ExecutionCommandUseCase.class);
        BenchmarkDiffService diffService = Mockito.mock(BenchmarkDiffService.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        ProjectRepositoryRefRepository projectRepositoryRefRepository = Mockito.mock(ProjectRepositoryRefRepository.class);
        TaskExecutor taskExecutor = Runnable::run;
        BenchmarkService service = new BenchmarkService(
                benchmarkRepository,
                projectRepository,
                projectRepositoryRefRepository,
                skillRepository,
                runtimeRunRepository,
                gateInstanceRepository,
                runStateTxService,
                Mockito.mock(RunRepositoryRepository.class),
                runLifecycleService,
                gateDecisionService,
                runtimeCommandService,
                diffService,
                settingsService,
                new ObjectMapper(),
                taskExecutor,
                fixedClock()
        );

        UUID projectId = UUID.randomUUID();
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(Project.builder()
                .id(projectId)
                .name("demo")
                .build()));
        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.createCase("Add guard clause", projectId, "rule benchmark", "RULE", "skill-a", null, null, "tester")
        );

        Assertions.assertEquals("Invalid artifact_type: RULE (expected SKILL)", ex.getMessage());
    }

    @Test
    void startRunInfersAgentFromSkillArtifacts() {
        BenchmarkRepository benchmarkRepository = Mockito.mock(BenchmarkRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
        ExecutionRunRepository runtimeRunRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RunLifecycleService runLifecycleService = Mockito.mock(RunLifecycleService.class);
        GateDecisionService gateDecisionService = Mockito.mock(GateDecisionService.class);
        ExecutionCommandUseCase runtimeCommandService = Mockito.mock(ExecutionCommandUseCase.class);
        BenchmarkDiffService diffService = Mockito.mock(BenchmarkDiffService.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        ProjectRepositoryRefRepository projectRepositoryRefRepository = Mockito.mock(ProjectRepositoryRefRepository.class);
        TaskExecutor taskExecutor = Runnable::run;
        BenchmarkService service = new BenchmarkService(
                benchmarkRepository,
                projectRepository,
                projectRepositoryRefRepository,
                skillRepository,
                runtimeRunRepository,
                gateInstanceRepository,
                runStateTxService,
                Mockito.mock(RunRepositoryRepository.class),
                runLifecycleService,
                gateDecisionService,
                runtimeCommandService,
                diffService,
                settingsService,
                new ObjectMapper(),
                taskExecutor,
                fixedClock()
        );

        UUID caseId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        BenchmarkCaseEntity benchCase = BenchmarkCaseEntity.builder()
                .id(caseId)
                .name("skill benchmark")
                .instruction("Add guard clause")
                .projectId(projectId)
                .artifactType("SKILL")
                .artifactId("skill-a")
                .artifactBType(null)
                .artifactBId(null)
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();
        Project project = Project.builder()
                .id(projectId)
                .name("demo")
                .build();
        SkillVersion skillA = SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId("skill-a")
                .canonicalName("skill-a@1.0")
                .name("Skill A")
                .description("skill")
                .codingAgent(SkillProvider.GIGACODE)
                .skillMarkdown("# Skill A")
                .status(SkillStatus.PUBLISHED)
                .build();

        Mockito.when(benchmarkRepository.findCaseById(caseId)).thenReturn(Optional.of(benchCase));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(projectRepositoryRefRepository.findByProjectIdOrderByAliasAsc(projectId))
                .thenReturn(List.of(projectRepository(projectId)));
        Mockito.when(settingsService.getWorkspaceRoot()).thenReturn("/tmp/hgd-bench-tests");
        Mockito.when(skillRepository.findFirstBySkillIdAndStatusOrderBySavedAtDesc(
                Mockito.eq("skill-a"),
                Mockito.any(SkillStatus.class)
        )).thenReturn(Optional.of(skillA));
        Mockito.when(benchmarkRepository.saveRun(Mockito.any(BenchmarkRunEntity.class)))
                .thenAnswer((inv) -> inv.getArgument(0));

        BenchmarkRunEntity run = service.startRun(caseId, null, null, null, null, null, "tester");

        Assertions.assertEquals("gigacode", run.getCodingAgent());
    }

    @Test
    void startRunBuildsBenchmarkSnapshotValidAgainstFlowValidatorAndAiSchema() throws Exception {
        BenchmarkRepository benchmarkRepository = Mockito.mock(BenchmarkRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
        ExecutionRunRepository runtimeRunRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RunLifecycleService runLifecycleService = Mockito.mock(RunLifecycleService.class);
        GateDecisionService gateDecisionService = Mockito.mock(GateDecisionService.class);
        ExecutionCommandUseCase runtimeCommandService = Mockito.mock(ExecutionCommandUseCase.class);
        BenchmarkDiffService diffService = Mockito.mock(BenchmarkDiffService.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        ProjectRepositoryRefRepository projectRepositoryRefRepository = Mockito.mock(ProjectRepositoryRefRepository.class);
        TaskExecutor taskExecutor = Runnable::run;
        ObjectMapper objectMapper = new ObjectMapper();
        BenchmarkService service = new BenchmarkService(
                benchmarkRepository,
                projectRepository,
                projectRepositoryRefRepository,
                skillRepository,
                runtimeRunRepository,
                gateInstanceRepository,
                runStateTxService,
                Mockito.mock(RunRepositoryRepository.class),
                runLifecycleService,
                gateDecisionService,
                runtimeCommandService,
                diffService,
                settingsService,
                objectMapper,
                taskExecutor,
                fixedClock()
        );

        UUID caseId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        BenchmarkCaseEntity benchCase = BenchmarkCaseEntity.builder()
                .id(caseId)
                .name("skill benchmark")
                .instruction("Add guard clause")
                .projectId(projectId)
                .artifactType("SKILL")
                .artifactId("skill-a")
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();
        Project project = Project.builder()
                .id(projectId)
                .name("demo")
                .build();
        SkillVersion skillA = SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId("skill-a")
                .canonicalName("skill-a@1.0")
                .name("Skill A")
                .description("skill")
                .codingAgent(SkillProvider.GIGACODE)
                .skillMarkdown("# Skill A")
                .status(SkillStatus.PUBLISHED)
                .build();

        Mockito.when(benchmarkRepository.findCaseById(caseId)).thenReturn(Optional.of(benchCase));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(projectRepositoryRefRepository.findByProjectIdOrderByAliasAsc(projectId))
                .thenReturn(List.of(projectRepository(projectId)));
        Mockito.when(settingsService.getWorkspaceRoot()).thenReturn("/tmp/hgd-bench-tests");
        Mockito.when(skillRepository.findFirstBySkillIdAndStatusOrderBySavedAtDesc(
                Mockito.eq("skill-a"),
                Mockito.any(SkillStatus.class)
        )).thenReturn(Optional.of(skillA));
        Mockito.when(benchmarkRepository.saveRun(Mockito.any(BenchmarkRunEntity.class)))
                .thenAnswer((inv) -> inv.getArgument(0));

        service.startRun(caseId, null, null, null, null, null, "tester");

        ArgumentCaptor<String> flowSnapshotCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<RunLaunchSource> launchSourceCaptor = ArgumentCaptor.forClass(RunLaunchSource.class);
        Mockito.verify(runStateTxService, Mockito.atLeastOnce()).createRun(
                Mockito.any(UUID.class),
                Mockito.eq(projectId),
                Mockito.anyString(),
                Mockito.anyString(),
                flowSnapshotCaptor.capture(),
                launchSourceCaptor.capture(),
                Mockito.any(),
                Mockito.nullable(String.class),
                Mockito.any(),
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.eq("tester"),
                Mockito.any(Instant.class),
                Mockito.eq(RunGateMode.REQUIRE_ALL_GATES),
                Mockito.eq(false),
                Mockito.eq(false)
        );
        Assertions.assertEquals("benchmark", launchSourceCaptor.getValue().apiValue());

        String flowSnapshotJson = flowSnapshotCaptor.getValue();
        FlowModel flowModel = objectMapper.readValue(flowSnapshotJson, FlowModel.class);
        List<String> validationErrors = new FlowValidator().validate(flowModel);
        Assertions.assertTrue(validationErrors.isEmpty(), "Expected benchmark flow to be valid but got: " + validationErrors);

        JsonNode root = objectMapper.readTree(flowSnapshotJson);
        JsonNode aiNode = root.get("nodes").get(0);
        new JsonSchemaValidator(objectMapper).validate(aiNode, "schemas/node-ai.schema.json");
    }

    @Test
    void startRunRejectsDifferentAgentsForSkillArtifacts() {
        BenchmarkRepository benchmarkRepository = Mockito.mock(BenchmarkRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
        ExecutionRunRepository runtimeRunRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RunLifecycleService runLifecycleService = Mockito.mock(RunLifecycleService.class);
        GateDecisionService gateDecisionService = Mockito.mock(GateDecisionService.class);
        ExecutionCommandUseCase runtimeCommandService = Mockito.mock(ExecutionCommandUseCase.class);
        BenchmarkDiffService diffService = Mockito.mock(BenchmarkDiffService.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        ProjectRepositoryRefRepository projectRepositoryRefRepository = Mockito.mock(ProjectRepositoryRefRepository.class);
        TaskExecutor taskExecutor = Runnable::run;
        BenchmarkService service = new BenchmarkService(
                benchmarkRepository,
                projectRepository,
                projectRepositoryRefRepository,
                skillRepository,
                runtimeRunRepository,
                gateInstanceRepository,
                runStateTxService,
                Mockito.mock(RunRepositoryRepository.class),
                runLifecycleService,
                gateDecisionService,
                runtimeCommandService,
                diffService,
                settingsService,
                new ObjectMapper(),
                taskExecutor,
                fixedClock()
        );

        UUID caseId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        BenchmarkCaseEntity benchCase = BenchmarkCaseEntity.builder()
                .id(caseId)
                .instruction("Refactor logging")
                .projectId(projectId)
                .artifactType("SKILL")
                .artifactId("skill-a")
                .artifactBType("SKILL")
                .artifactBId("skill-b")
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();
        Project project = Project.builder()
                .id(projectId)
                .name("demo")
                .build();
        SkillVersion skillA = SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId("skill-a")
                .canonicalName("skill-a@1.0")
                .name("Skill A")
                .description("skill")
                .codingAgent(SkillProvider.GIGACODE)
                .skillMarkdown("# Skill A")
                .status(SkillStatus.PUBLISHED)
                .build();
        SkillVersion skillB = SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId("skill-b")
                .canonicalName("skill-b@1.0")
                .name("Skill B")
                .description("skill")
                .codingAgent(SkillProvider.CLAUDE)
                .skillMarkdown("# Skill B")
                .status(SkillStatus.PUBLISHED)
                .build();

        Mockito.when(benchmarkRepository.findCaseById(caseId)).thenReturn(Optional.of(benchCase));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(skillRepository.findFirstBySkillIdAndStatusOrderBySavedAtDesc(
                Mockito.eq("skill-a"),
                Mockito.any(SkillStatus.class)
        )).thenReturn(Optional.of(skillA));
        Mockito.when(skillRepository.findFirstBySkillIdAndStatusOrderBySavedAtDesc(
                Mockito.eq("skill-b"),
                Mockito.any(SkillStatus.class)
        )).thenReturn(Optional.of(skillB));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.startRun(caseId, null, null, null, null, null, "tester")
        );
        Assertions.assertEquals("artifact A and B must use the same coding_agent", ex.getMessage());
    }

    @Test
    void rerunUsesSourceRunParametersWhenOverridesAreMissing() {
        BenchmarkRepository benchmarkRepository = Mockito.mock(BenchmarkRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
        ExecutionRunRepository runtimeRunRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RunLifecycleService runLifecycleService = Mockito.mock(RunLifecycleService.class);
        GateDecisionService gateDecisionService = Mockito.mock(GateDecisionService.class);
        ExecutionCommandUseCase runtimeCommandService = Mockito.mock(ExecutionCommandUseCase.class);
        BenchmarkDiffService diffService = Mockito.mock(BenchmarkDiffService.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        ProjectRepositoryRefRepository projectRepositoryRefRepository = Mockito.mock(ProjectRepositoryRefRepository.class);
        TaskExecutor taskExecutor = Runnable::run;
        BenchmarkService service = new BenchmarkService(
                benchmarkRepository,
                projectRepository,
                projectRepositoryRefRepository,
                skillRepository,
                runtimeRunRepository,
                gateInstanceRepository,
                runStateTxService,
                Mockito.mock(RunRepositoryRepository.class),
                runLifecycleService,
                gateDecisionService,
                runtimeCommandService,
                diffService,
                settingsService,
                new ObjectMapper(),
                taskExecutor,
                fixedClock()
        );

        UUID sourceRunId = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        UUID caseProjectId = UUID.randomUUID();
        UUID sourceProjectId = UUID.randomUUID();
        UUID sourceRunAId = UUID.randomUUID();
        UUID sourceVersionA = UUID.randomUUID();
        UUID sourceVersionB = UUID.randomUUID();

        BenchmarkRunEntity sourceRun = BenchmarkRunEntity.builder()
                .id(sourceRunId)
                .caseId(caseId)
                .artifactType(ArtifactType.SKILL)
                .artifactId("skill-a")
                .artifactVersionId(sourceVersionA)
                .artifactBType(ArtifactType.SKILL)
                .artifactBId("skill-b")
                .artifactBVersionId(sourceVersionB)
                .codingAgent("gigacode")
                .runAId(sourceRunAId)
                .status(BenchmarkStatus.COMPLETED)
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();

        BenchmarkCaseEntity benchCase = BenchmarkCaseEntity.builder()
                .id(caseId)
                .instruction("Case default instruction")
                .projectId(caseProjectId)
                .artifactType("SKILL")
                .artifactId("skill-a")
                .artifactBType("SKILL")
                .artifactBId("skill-b")
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();

        RunEntity sourceRuntimeRun = RunEntity.builder()
                .id(sourceRunAId)
                .projectId(sourceProjectId)
                .featureRequest("Source instruction")
                .build();

        Project sourceProject = Project.builder()
                .id(sourceProjectId)
                .name("source-project")
                .build();

        SkillVersion skillA = SkillVersion.builder()
                .id(sourceVersionA)
                .skillId("skill-a")
                .canonicalName("skill-a@1.0")
                .name("Skill A")
                .description("skill")
                .codingAgent(SkillProvider.GIGACODE)
                .skillMarkdown("# Skill A")
                .status(SkillStatus.PUBLISHED)
                .build();
        SkillVersion skillB = SkillVersion.builder()
                .id(sourceVersionB)
                .skillId("skill-b")
                .canonicalName("skill-b@1.0")
                .name("Skill B")
                .description("skill")
                .codingAgent(SkillProvider.GIGACODE)
                .skillMarkdown("# Skill B")
                .status(SkillStatus.PUBLISHED)
                .build();

        Mockito.when(benchmarkRepository.findRunById(sourceRunId)).thenReturn(Optional.of(sourceRun));
        Mockito.when(runtimeRunRepository.findById(sourceRunAId)).thenReturn(Optional.of(sourceRuntimeRun));
        Mockito.when(benchmarkRepository.findCaseById(caseId)).thenReturn(Optional.of(benchCase));
        Mockito.when(projectRepository.findById(sourceProjectId)).thenReturn(Optional.of(sourceProject));
        Mockito.when(projectRepositoryRefRepository.findByProjectIdOrderByAliasAsc(sourceProjectId))
                .thenReturn(List.of(projectRepository(sourceProjectId)));
        Mockito.when(settingsService.getWorkspaceRoot()).thenReturn("/tmp/hgd-bench-tests");
        Mockito.when(skillRepository.findById(sourceVersionA)).thenReturn(Optional.of(skillA));
        Mockito.when(skillRepository.findById(sourceVersionB)).thenReturn(Optional.of(skillB));
        Mockito.when(benchmarkRepository.saveRun(Mockito.any(BenchmarkRunEntity.class)))
                .thenAnswer((inv) -> inv.getArgument(0));

        BenchmarkRunEntity rerun = service.rerun(sourceRunId, null, null, null, null, null, "tester");

        Assertions.assertEquals("gigacode", rerun.getCodingAgent());
        Assertions.assertEquals(sourceVersionA, rerun.getArtifactVersionId());
        Assertions.assertEquals(sourceVersionB, rerun.getArtifactBVersionId());
        Assertions.assertEquals(sourceRunId, rerun.getSourceRunId());
        Mockito.verify(projectRepository).findById(sourceProjectId);
        Mockito.verify(projectRepository, Mockito.never()).findById(caseProjectId);
        Mockito.verify(runStateTxService, Mockito.times(2)).createRun(
                Mockito.any(UUID.class),
                Mockito.eq(sourceProjectId),
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(),
                Mockito.nullable(String.class),
                Mockito.any(),
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.anyString(),
                Mockito.eq("Source instruction"),
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.eq("tester"),
                Mockito.any(Instant.class),
                Mockito.eq(RunGateMode.REQUIRE_ALL_GATES),
                Mockito.eq(false),
                Mockito.eq(false)
        );
    }

    @Test
    void listAllRunsTransitionsRunningBenchmarkToWaitingComparison() {
        BenchmarkRepository benchmarkRepository = Mockito.mock(BenchmarkRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
        ExecutionRunRepository runtimeRunRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RunLifecycleService runLifecycleService = Mockito.mock(RunLifecycleService.class);
        GateDecisionService gateDecisionService = Mockito.mock(GateDecisionService.class);
        ExecutionCommandUseCase runtimeCommandService = Mockito.mock(ExecutionCommandUseCase.class);
        BenchmarkDiffService diffService = Mockito.mock(BenchmarkDiffService.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        TaskExecutor taskExecutor = Runnable::run;
        BenchmarkService service = new BenchmarkService(
                benchmarkRepository,
                projectRepository,
                Mockito.mock(ProjectRepositoryRefRepository.class),
                skillRepository,
                runtimeRunRepository,
                gateInstanceRepository,
                runStateTxService,
                Mockito.mock(RunRepositoryRepository.class),
                runLifecycleService,
                gateDecisionService,
                runtimeCommandService,
                diffService,
                settingsService,
                new ObjectMapper(),
                taskExecutor,
                fixedClock()
        );

        UUID runAId = UUID.randomUUID();
        UUID runBId = UUID.randomUUID();
        BenchmarkRunEntity benchmarkRun = BenchmarkRunEntity.builder()
                .id(UUID.randomUUID())
                .caseId(UUID.randomUUID())
                .status(BenchmarkStatus.RUNNING)
                .runAId(runAId)
                .runBId(runBId)
                .artifactId("artifact-a")
                .artifactType(ArtifactType.SKILL)
                .codingAgent("qwen")
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();

        RunEntity runA = RunEntity.builder().id(runAId).status(RunStatus.WAITING_GATE).build();
        RunEntity runB = RunEntity.builder().id(runBId).status(RunStatus.WAITING_GATE).build();

        Mockito.when(benchmarkRepository.findAllRunsByOrderByCreatedAtDesc()).thenReturn(List.of(benchmarkRun));
        Mockito.when(runtimeRunRepository.findById(runAId)).thenReturn(Optional.of(runA));
        Mockito.when(runtimeRunRepository.findById(runBId)).thenReturn(Optional.of(runB));
        Mockito.when(diffService.computeGitDiff(runA)).thenReturn("diff-a");
        Mockito.when(diffService.computeGitDiff(runB)).thenReturn("diff-b");
        Mockito.when(diffService.computeDiffOfDiffs("diff-a", "diff-b")).thenReturn("diff-of-diffs");
        Mockito.when(benchmarkRepository.saveRun(Mockito.any(BenchmarkRunEntity.class)))
                .thenAnswer((inv) -> inv.getArgument(0));

        List<BenchmarkRunEntity> runs = service.listAllRuns();

        Assertions.assertEquals(1, runs.size());
        Assertions.assertEquals(BenchmarkStatus.WAITING_COMPARISON, runs.get(0).getStatus());
        Assertions.assertEquals("diff-a", runs.get(0).getDiffA());
        Assertions.assertEquals("diff-b", runs.get(0).getDiffB());
        Assertions.assertEquals("diff-of-diffs", runs.get(0).getDiffOfDiffs());
    }

    @Test
    void listRunsByCaseTransitionsRunningBenchmarkToFailedWhenAnyRunFails() {
        BenchmarkRepository benchmarkRepository = Mockito.mock(BenchmarkRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
        ExecutionRunRepository runtimeRunRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RunLifecycleService runLifecycleService = Mockito.mock(RunLifecycleService.class);
        GateDecisionService gateDecisionService = Mockito.mock(GateDecisionService.class);
        ExecutionCommandUseCase runtimeCommandService = Mockito.mock(ExecutionCommandUseCase.class);
        BenchmarkDiffService diffService = Mockito.mock(BenchmarkDiffService.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        TaskExecutor taskExecutor = Runnable::run;
        BenchmarkService service = new BenchmarkService(
                benchmarkRepository,
                projectRepository,
                Mockito.mock(ProjectRepositoryRefRepository.class),
                skillRepository,
                runtimeRunRepository,
                gateInstanceRepository,
                runStateTxService,
                Mockito.mock(RunRepositoryRepository.class),
                runLifecycleService,
                gateDecisionService,
                runtimeCommandService,
                diffService,
                settingsService,
                new ObjectMapper(),
                taskExecutor,
                fixedClock()
        );

        UUID caseId = UUID.randomUUID();
        UUID runAId = UUID.randomUUID();
        UUID runBId = UUID.randomUUID();
        BenchmarkRunEntity benchmarkRun = BenchmarkRunEntity.builder()
                .id(UUID.randomUUID())
                .caseId(caseId)
                .status(BenchmarkStatus.RUNNING)
                .runAId(runAId)
                .runBId(runBId)
                .artifactId("artifact-a")
                .artifactType(ArtifactType.SKILL)
                .codingAgent("qwen")
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();

        RunEntity runA = RunEntity.builder().id(runAId).status(RunStatus.FAILED).build();
        RunEntity runB = RunEntity.builder().id(runBId).status(RunStatus.WAITING_GATE).build();

        Mockito.when(benchmarkRepository.findRunsByCaseIdOrderByCreatedAtDesc(caseId)).thenReturn(List.of(benchmarkRun));
        Mockito.when(runtimeRunRepository.findById(runAId)).thenReturn(Optional.of(runA));
        Mockito.when(runtimeRunRepository.findById(runBId)).thenReturn(Optional.of(runB));
        Mockito.when(benchmarkRepository.saveRun(Mockito.any(BenchmarkRunEntity.class)))
                .thenAnswer((inv) -> inv.getArgument(0));

        List<BenchmarkRunEntity> runs = service.listRunsByCase(caseId);

        Assertions.assertEquals(1, runs.size());
        Assertions.assertEquals(BenchmarkStatus.FAILED, runs.get(0).getStatus());
    }

    private ClockPort fixedClock() {
        ClockPort clockPort = Mockito.mock(ClockPort.class);
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-01-01T00:00:00Z"));
        return clockPort;
    }

    private ProjectRepositoryEntity projectRepository(UUID projectId) {
        return ProjectRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .alias("main")
                .repoUrl("https://example.com/project.git")
                .defaultBranch("main")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }
}
