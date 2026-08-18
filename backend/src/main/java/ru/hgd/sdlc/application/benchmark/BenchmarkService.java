package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.benchmark.command.*;
import ru.hgd.sdlc.application.benchmark.port.in.BenchmarkCommandUseCase;
import ru.hgd.sdlc.application.benchmark.port.in.BenchmarkQueryUseCase;
import ru.hgd.sdlc.application.benchmark.port.out.BenchmarkRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.service.GateDecisionService;
import ru.hgd.sdlc.application.execution.service.RunLifecycleService;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.model.RunModelResolution;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.benchmark.*;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

@Service
public class BenchmarkService implements BenchmarkQueryUseCase, BenchmarkCommandUseCase {
    private static final Logger log = LoggerFactory.getLogger(BenchmarkService.class);
    private static final List<GateStatus> OPEN_GATE_STATUSES = List.of(
            GateStatus.AWAITING_INPUT,
            GateStatus.AWAITING_DECISION,
            GateStatus.FAILED_VALIDATION
    );
    private static final User BENCHMARK_SYSTEM_USER = User.builder()
            .id(UUID.fromString("00000000-0000-0000-0000-000000000001"))
            .username("benchmark-system")
            .displayName("Benchmark System")
            .role(Role.ADMIN)
            .roles(Set.of(Role.ADMIN))
            .passwordHash("")
            .enabled(true)
            .createdAt(Instant.EPOCH)
            .build();

    private final BenchmarkRepository benchmarkRepository;

    private final ProjectRepository projectRepository;
    private final ProjectRepositoryRefRepository projectRepositoryRefRepository;
    private final SkillRepository skillRepository;
    private final ExecutionRunRepository runtimeRunRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final RunStateTxService runStateTxService;
    private final RunRepositoryRepository runRepositoryRepository;
    private final RunLifecycleService runLifecycleService;
    private final GateDecisionService gateDecisionService;
    private final ExecutionCommandUseCase executionCommandUseCase;
    private final BenchmarkDiffService diffService;
    private final SettingsService settingsService;
    private final ObjectMapper objectMapper;
    private final TaskExecutor taskExecutor;
    private final ClockPort clockPort;
    private RunModelResolutionService runModelResolutionService;

    public BenchmarkService(
            BenchmarkRepository benchmarkRepository,
            ProjectRepository projectRepository,
            ProjectRepositoryRefRepository projectRepositoryRefRepository,
            SkillRepository skillRepository,
            ExecutionRunRepository runtimeRunRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            RunStateTxService runStateTxService,
            RunRepositoryRepository runRepositoryRepository,
            RunLifecycleService runLifecycleService,
            GateDecisionService gateDecisionService,
            ExecutionCommandUseCase executionCommandUseCase,
            BenchmarkDiffService diffService,
            SettingsService settingsService,
            ObjectMapper objectMapper,
            TaskExecutor taskExecutor,
            ClockPort clockPort
    ) {
        this.benchmarkRepository = benchmarkRepository;
        this.projectRepository = projectRepository;
        this.projectRepositoryRefRepository = projectRepositoryRefRepository;
        this.skillRepository = skillRepository;
        this.runtimeRunRepository = runtimeRunRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.runStateTxService = runStateTxService;
        this.runRepositoryRepository = runRepositoryRepository;
        this.runLifecycleService = runLifecycleService;
        this.gateDecisionService = gateDecisionService;
        this.executionCommandUseCase = executionCommandUseCase;
        this.diffService = diffService;
        this.settingsService = settingsService;
        this.objectMapper = objectMapper;
        this.taskExecutor = taskExecutor;
        this.clockPort = clockPort;
    }

    @Autowired
    void setRunModelResolutionService(RunModelResolutionService runModelResolutionService) {
        this.runModelResolutionService = runModelResolutionService;
    }

    @Override
    @Transactional
    public BenchmarkCaseEntity createCase(CreateBenchmarkCaseCommand command) {
        return createCase(
                command.instruction(),
                command.projectId(),
                command.name(),
                command.artifactType(),
                command.artifactId(),
                command.artifactTypeB(),
                command.artifactIdB(),
                command.createdBy()
        );
    }

    @Transactional
    public BenchmarkCaseEntity createCase(String instruction, UUID projectId, String name,
                                          String artifactType, String artifactId,
                                          String artifactTypeB, String artifactIdB,
                                          String createdBy) {
        if (instruction == null || instruction.isBlank()) {
            throw new ValidationException("instruction is required");
        }
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        projectRepository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));

        String normalizedArtifactType = normalizeOptional(artifactType);
        String normalizedArtifactId = normalizeOptional(artifactId);
        if (normalizedArtifactType == null ^ normalizedArtifactId == null) {
            throw new ValidationException("artifact_type and artifact_id must be provided together");
        }
        String normalizedArtifactTypeB = normalizeOptional(artifactTypeB);
        String normalizedArtifactIdB = normalizeOptional(artifactIdB);
        if (normalizedArtifactTypeB == null && normalizedArtifactIdB != null) {
            normalizedArtifactTypeB = normalizedArtifactType;
        }
        if (normalizedArtifactTypeB == null ^ normalizedArtifactIdB == null) {
            throw new ValidationException("artifact_type_b and artifact_id_b must be provided together");
        }
        if (normalizedArtifactIdB != null && normalizedArtifactId == null) {
            throw new ValidationException("artifact A must be configured when artifact B is provided");
        }

        ArtifactType parsedTypeA = null;
        ArtifactType parsedTypeB = null;
        if (normalizedArtifactType != null) {
            parsedTypeA = parseArtifactType(normalizedArtifactType);
            // Validate configured artifact up-front so Start Run does not fail later.
            resolveArtifactCanonicalName(parsedTypeA, normalizedArtifactId, null);
            normalizedArtifactType = parsedTypeA.name();
        }
        if (normalizedArtifactTypeB != null) {
            parsedTypeB = parseArtifactType(normalizedArtifactTypeB);
            if (parsedTypeA != null && parsedTypeA != parsedTypeB) {
                throw new ValidationException("artifact B type must match artifact A type");
            }
            resolveArtifactCanonicalName(parsedTypeB, normalizedArtifactIdB, null);
            normalizedArtifactTypeB = parsedTypeB.name();
        }

        BenchmarkCaseEntity entity = BenchmarkCaseEntity.builder()
                .id(UUID.randomUUID())
                .instruction(instruction.trim())
                .projectId(projectId)
                .name(name != null ? name.trim() : null)
                .artifactType(normalizedArtifactType)
                .artifactId(normalizedArtifactId)
                .artifactBType(normalizedArtifactTypeB)
                .artifactBId(normalizedArtifactIdB)
                .createdBy(createdBy)
                .createdAt(clockPort.now())
                .build();
        return benchmarkRepository.saveCase(entity);
    }

    @Override
    @Transactional
    public void deleteCase(DeleteBenchmarkCaseCommand command) {
        deleteCase(command.caseId());
    }

    @Transactional
    public void deleteCase(UUID caseId) {
        if (!benchmarkRepository.existsCaseById(caseId)) {
            throw new NotFoundException("BenchmarkCase not found: " + caseId);
        }
        benchmarkRepository.deleteRunsByCaseId(caseId);
        benchmarkRepository.deleteCaseById(caseId);
    }

    @Override
    @Transactional
    public BenchmarkRunEntity startRun(StartBenchmarkRunCommand command) {
        return startRun(
                command.caseId(),
                command.instructionOverride(),
                command.projectIdOverride(),
                command.codingAgent(),
                command.artifactVersionIdOverride(),
                command.artifactVersionIdBOverride(),
                command.createdBy()
        );
    }

    @Transactional
    public BenchmarkRunEntity startRun(
            UUID caseId,
            String instructionOverride,
            UUID projectIdOverride,
            String codingAgent,
            UUID artifactVersionIdOverride,
            UUID artifactVersionIdBOverride,
            String createdBy
    ) {
        BenchmarkCaseEntity benchCase = benchmarkRepository.findCaseById(caseId)
                .orElseThrow(() -> new NotFoundException("BenchmarkCase not found: " + caseId));

        if (benchCase.getArtifactType() == null || benchCase.getArtifactId() == null) {
            throw new ValidationException("Benchmark case has no artifact configured");
        }

        String artifactRefA = normalizeOptional(benchCase.getArtifactId());
        if (artifactRefA == null) {
            throw new ValidationException("Benchmark case has invalid artifact_id");
        }

        ArtifactType typeA = parseArtifactType(benchCase.getArtifactType());
        ResolvedArtifact resolvedA = resolveArtifact(typeA, artifactRefA, artifactVersionIdOverride);
        log.debug("startRun: resolved canonicalNameA='{}' for artifactRefA='{}'", resolvedA.canonicalName(), artifactRefA);

        String artifactRefB = normalizeOptional(benchCase.getArtifactBId());
        String artifactTypeBRaw = normalizeOptional(benchCase.getArtifactBType());
        ArtifactType typeB = null;
        ResolvedArtifact resolvedB = null;
        if (artifactRefB != null || artifactTypeBRaw != null) {
            if (artifactRefB == null) {
                throw new ValidationException("Benchmark case has invalid artifact_id_b");
            }
            typeB = artifactTypeBRaw != null ? parseArtifactType(artifactTypeBRaw) : typeA;
            if (typeA != typeB) {
                throw new ValidationException("artifact B type must match artifact A type");
            }
            resolvedB = resolveArtifact(typeB, artifactRefB, artifactVersionIdBOverride);
            log.debug("startRun: resolved canonicalNameB='{}' for artifactRefB='{}'", resolvedB.canonicalName(), artifactRefB);
        }

        UUID effectiveProjectId = projectIdOverride != null ? projectIdOverride : benchCase.getProjectId();
        Project project = projectRepository.findById(effectiveProjectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + effectiveProjectId));

        String effectiveCodingAgent = resolveEffectiveCodingAgent(codingAgent, typeA, artifactRefA, typeB, artifactRefB);
        String instruction = (instructionOverride != null && !instructionOverride.isBlank())
                ? instructionOverride.trim() : benchCase.getInstruction();

        UUID benchmarkRunId = UUID.randomUUID();

        // Build flow snapshots
        FlowModel flowA = buildFlow(benchmarkRunId, "a", instruction, typeA, resolvedA.canonicalName(), effectiveCodingAgent);
        FlowModel flowB = buildFlow(benchmarkRunId, "b", instruction, typeB,
                resolvedB != null ? resolvedB.canonicalName() : null, effectiveCodingAgent);

        String modelResolutionAJson = null;
        String modelResolutionBJson = null;
        if (runModelResolutionService != null) {
            List<AcpModelInfo> availableModels = runModelResolutionService.loadModels(effectiveCodingAgent);
            RunModelResolution resolutionA = runModelResolutionService.resolve(flowA, availableModels, null, false);
            RunModelResolution resolutionB = runModelResolutionService.resolve(flowB, availableModels, null, false);
            flowA = resolutionA.resolvedFlow();
            flowB = resolutionB.resolvedFlow();
            modelResolutionAJson = modelResolutionJson(resolutionA);
            modelResolutionBJson = modelResolutionJson(resolutionB);
        }

        String flowAJson = toJson(flowA);
        String flowBJson = toJson(flowB);

        // Create the two runtime runs
        UUID runAId = UUID.randomUUID();
        UUID runBId = UUID.randomUUID();
        Instant now = clockPort.now();
        String workspaceRoot = settingsService.getWorkspaceRoot();

        Path runARootPath = Path.of(workspaceRoot).resolve(runAId.toString()).toAbsolutePath().normalize();
        Path runBRootPath = Path.of(workspaceRoot).resolve(runBId.toString()).toAbsolutePath().normalize();

        List<ProjectRepositoryEntity> projectRepositories = projectRepositoryRefRepository
                .findByProjectIdOrderByAliasAsc(project.getId());
        if (projectRepositories.isEmpty()) {
            throw new ValidationException("Project repositories must include at least one repository");
        }
        ProjectRepositoryEntity primaryRepository = projectRepositories.getFirst();
        String targetBranch = primaryRepository.getDefaultBranch() != null ? primaryRepository.getDefaultBranch() : "main";

        createBenchmarkRuntimeRun(
                runAId,
                project.getId(),
                targetBranch,
                "benchmark:" + benchmarkRunId + ":a",
                flowAJson,
                modelResolutionAJson,
                "benchmark-" + benchmarkRunId + "-a",
                instruction,
                runARootPath.toString(),
                createdBy,
                now
        );
        saveBenchmarkRunRepository(runAId, primaryRepository, targetBranch, "benchmark-" + benchmarkRunId + "-a", now);

        createBenchmarkRuntimeRun(
                runBId,
                project.getId(),
                targetBranch,
                "benchmark:" + benchmarkRunId + ":b",
                flowBJson,
                modelResolutionBJson,
                "benchmark-" + benchmarkRunId + "-b",
                instruction,
                runBRootPath.toString(),
                createdBy,
                now
        );
        saveBenchmarkRunRepository(runBId, primaryRepository, targetBranch, "benchmark-" + benchmarkRunId + "-b", now);

        // Persist BenchmarkRun
        BenchmarkRunEntity benchmarkRun = BenchmarkRunEntity.builder()
                .id(benchmarkRunId)
                .caseId(caseId)
                .artifactType(typeA)
                .artifactId(artifactRefA)
                .artifactVersionId(resolvedA.versionId())
                .artifactBType(typeB)
                .artifactBId(artifactRefB)
                .artifactBVersionId(resolvedB != null ? resolvedB.versionId() : null)
                .codingAgent(effectiveCodingAgent)
                .runAId(runAId)
                .runBId(runBId)
                .status(BenchmarkStatus.RUNNING)
                .createdBy(createdBy)
                .createdAt(now)
                .build();
        benchmarkRepository.saveRun(benchmarkRun);

        // Start both runs async
        taskExecutor.execute(() -> {
            try {
                runLifecycleService.startRun(runAId);
            } catch (Exception ex) {
                log.error("Failed to start benchmark run A id={}", runAId, ex);
            }
        });
        taskExecutor.execute(() -> {
            try {
                runLifecycleService.startRun(runBId);
            } catch (Exception ex) {
                log.error("Failed to start benchmark run B id={}", runBId, ex);
            }
        });

        return benchmarkRun;
    }

    private void saveBenchmarkRunRepository(
            UUID runId,
            ProjectRepositoryEntity projectRepository,
            String targetBranch,
            String workBranch,
            Instant now
    ) {
        runRepositoryRepository.saveAll(List.of(RunRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .projectRepositoryId(projectRepository.getId())
                .alias(projectRepository.getAlias())
                .repoUrl(projectRepository.getRepoUrl())
                .targetBranch(targetBranch)
                .workBranch(workBranch)
                .selectionOrder(0)
                .publishStatus(RunPublishStatus.SKIPPED)
                .pushStatus(RunPublishStatus.SKIPPED)
                .prStatus(RunPublishStatus.SKIPPED)
                .createdAt(now)
                .updatedAt(now)
                .build()));
    }

    private void createBenchmarkRuntimeRun(
            UUID runId,
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String flowSnapshotJson,
            String modelResolutionJson,
            String workBranch,
            String instruction,
            String workspaceRoot,
            String createdBy,
            Instant createdAt
    ) {
        if (modelResolutionJson == null) {
            runStateTxService.createRun(
                    runId, projectId, targetBranch, flowCanonicalName, flowSnapshotJson,
                    RunLaunchSource.RUN_CONSOLE, AiSessionMode.ISOLATED_ATTEMPT_SESSIONS, null,
                    RunPublishMode.LOCAL, workBranch, null, RunPublishStatus.SKIPPED,
                    RunPublishStatus.SKIPPED, RunPublishStatus.SKIPPED, "ai_node", instruction,
                    "[]", workspaceRoot, createdBy, createdAt, RunGateMode.REQUIRE_ALL_GATES,
                    false, false
            );
            return;
        }
        runStateTxService.createRun(
                runId, projectId, targetBranch, flowCanonicalName, flowSnapshotJson, modelResolutionJson,
                RunLaunchSource.RUN_CONSOLE, AiSessionMode.ISOLATED_ATTEMPT_SESSIONS, null,
                RunPublishMode.LOCAL, workBranch, null, RunPublishStatus.SKIPPED,
                RunPublishStatus.SKIPPED, RunPublishStatus.SKIPPED, "ai_node", instruction,
                "[]", workspaceRoot, createdBy, createdAt, RunGateMode.REQUIRE_ALL_GATES,
                false, false
        );
    }

    @Override
    @Transactional
    public BenchmarkRunEntity getBenchmarkRun(UUID benchmarkRunId) {
        BenchmarkRunEntity br = benchmarkRepository.findRunById(benchmarkRunId)
                .orElseThrow(() -> new NotFoundException("BenchmarkRun not found: " + benchmarkRunId));

        if (br.getStatus() == BenchmarkStatus.RUNNING) {
            checkAndTransitionToWaitingComparison(br);
        } else if ((br.getStatus() == BenchmarkStatus.WAITING_COMPARISON || br.getStatus() == BenchmarkStatus.COMPLETED)
                && isBlank(br.getDiffA()) && isBlank(br.getDiffB())) {
            recomputeDiffs(br);
        }
        return br;
    }

    @Transactional
    public BenchmarkRunEntity submitVerdict(
            UUID benchmarkRunId,
            String verdictStr,
            String actorUsername,
            String reviewComment,
            String lineCommentsJson,
            String decisionScoresJson
    ) {
        BenchmarkRunEntity br = benchmarkRepository.findRunById(benchmarkRunId)
                .orElseThrow(() -> new NotFoundException("BenchmarkRun not found: " + benchmarkRunId));

        if (br.getStatus() != BenchmarkStatus.WAITING_COMPARISON) {
            throw new ValidationException("BenchmarkRun is not in WAITING_COMPARISON state");
        }

        BenchmarkVerdict verdict = parseVerdict(verdictStr);

        // Approve both gates
        approveRunGate(br.getRunAId(), actorUsername);
        approveRunGate(br.getRunBId(), actorUsername);

        br.setHumanVerdict(verdict);
        br.setReviewComment(normalizeOptional(reviewComment));
        br.setLineCommentsJson(normalizeOptional(lineCommentsJson));
        br.setDecisionScoresJson(normalizeOptional(decisionScoresJson));
        br.setStatus(BenchmarkStatus.COMPLETED);
        br.setCompletedAt(clockPort.now());
        return benchmarkRepository.saveRun(br);
    }

    @Override
    public List<BenchmarkCaseEntity> listCases() {
        return benchmarkRepository.findAllCasesByOrderByCreatedAtDesc();
    }

    @Override
    @Transactional
    public List<BenchmarkRunEntity> listRunsByCase(UUID caseId) {
        List<BenchmarkRunEntity> runs = benchmarkRepository.findRunsByCaseIdOrderByCreatedAtDesc(caseId);
        for (BenchmarkRunEntity run : runs) {
            if (run.getStatus() == BenchmarkStatus.RUNNING) {
                checkAndTransitionToWaitingComparison(run);
            } else if ((run.getStatus() == BenchmarkStatus.WAITING_COMPARISON
                    || run.getStatus() == BenchmarkStatus.COMPLETED)
                    && isBlank(run.getDiffA()) && isBlank(run.getDiffB())) {
                recomputeDiffs(run);
            }
        }
        return runs;
    }

    @Override
    @Transactional
    public List<BenchmarkRunEntity> listAllRuns() {
        List<BenchmarkRunEntity> runs = benchmarkRepository.findAllRunsByOrderByCreatedAtDesc();
        for (BenchmarkRunEntity run : runs) {
            if (run.getStatus() == BenchmarkStatus.RUNNING) {
                checkAndTransitionToWaitingComparison(run);
            } else if ((run.getStatus() == BenchmarkStatus.WAITING_COMPARISON
                    || run.getStatus() == BenchmarkStatus.COMPLETED)
                    && isBlank(run.getDiffA()) && isBlank(run.getDiffB())) {
                recomputeDiffs(run);
            }
        }
        return runs;
    }

    @Override
    @Transactional(readOnly = true)
    public List<BenchmarkDiffService.FileComparisonEntry> getRunFileComparison(UUID benchmarkRunId) {
        BenchmarkRunEntity br = benchmarkRepository.findRunById(benchmarkRunId)
                .orElseThrow(() -> new NotFoundException("BenchmarkRun not found: " + benchmarkRunId));
        if (br.getRunAId() == null || br.getRunBId() == null) {
            return List.of();
        }
        RunEntity runA = runtimeRunRepository.findById(br.getRunAId())
                .orElseThrow(() -> new NotFoundException("Run A not found: " + br.getRunAId()));
        RunEntity runB = runtimeRunRepository.findById(br.getRunBId())
                .orElseThrow(() -> new NotFoundException("Run B not found: " + br.getRunBId()));
        return diffService.compareRunFiles(runA, runB);
    }

    @Override
    @Transactional
    public BenchmarkRunEntity rerun(RerunBenchmarkRunCommand command) {
        return rerun(
                command.sourceRunId(),
                command.instructionOverride(),
                command.projectIdOverride(),
                command.codingAgent(),
                command.artifactVersionIdOverride(),
                command.artifactVersionIdBOverride(),
                command.actor()
        );
    }

    @Transactional
    public BenchmarkRunEntity rerun(
            UUID sourceRunId,
            String instructionOverride,
            UUID projectIdOverride,
            String codingAgent,
            UUID artifactVersionIdOverride,
            UUID artifactVersionIdBOverride,
            String actor
    ) {
        BenchmarkRunEntity src = benchmarkRepository.findRunById(sourceRunId)
                .orElseThrow(() -> new NotFoundException("BenchmarkRun not found: " + sourceRunId));
        RunEntity sourceRuntimeRun = src.getRunAId() != null
                ? runtimeRunRepository.findById(src.getRunAId()).orElse(null)
                : null;

        String effectiveInstruction = normalizeOptional(instructionOverride);
        if (effectiveInstruction == null && sourceRuntimeRun != null) {
            effectiveInstruction = normalizeOptional(sourceRuntimeRun.getFeatureRequest());
        }

        UUID effectiveProjectId = projectIdOverride != null
                ? projectIdOverride
                : (sourceRuntimeRun != null ? sourceRuntimeRun.getProjectId() : null);

        String effectiveCodingAgent = normalizeOptional(codingAgent);
        if (effectiveCodingAgent == null) {
            effectiveCodingAgent = normalizeOptional(src.getCodingAgent());
        }

        UUID effectiveVersionA = artifactVersionIdOverride != null ? artifactVersionIdOverride : src.getArtifactVersionId();
        UUID effectiveVersionB = artifactVersionIdBOverride != null ? artifactVersionIdBOverride : src.getArtifactBVersionId();
        BenchmarkRunEntity next = startRun(
                src.getCaseId(),
                effectiveInstruction,
                effectiveProjectId,
                effectiveCodingAgent,
                effectiveVersionA,
                effectiveVersionB,
                actor
        );
        next.setSourceRunId(sourceRunId);
        return benchmarkRepository.saveRun(next);
    }

    @Override
    @Transactional
    public BenchmarkRunEntity submitVerdict(SubmitBenchmarkVerdictCommand command) {
        return submitVerdict(
                command.benchmarkRunId(),
                command.verdict(),
                command.actorUsername(),
                command.reviewComment(),
                command.lineCommentsJson(),
                command.decisionScoresJson()
        );
    }

    // --- internal ---

    private record ResolvedArtifact(String canonicalName, UUID versionId) {}

    private ResolvedArtifact resolveArtifact(ArtifactType type, String artifactRef, UUID versionIdOverride) {
        String normalizedRef = normalizeOptional(artifactRef);
        SkillVersion skill = versionIdOverride != null
                ? skillRepository.findById(versionIdOverride)
                        .orElseThrow(() -> new NotFoundException("SkillVersion not found: " + versionIdOverride))
                : resolveSkillByReference(normalizedRef);
        return new ResolvedArtifact(skill.getCanonicalName(), skill.getId());
    }

    private void checkAndTransitionToWaitingComparison(BenchmarkRunEntity br) {
        if (br.getRunAId() == null || br.getRunBId() == null) {
            return;
        }
        RunEntity runA = runtimeRunRepository.findById(br.getRunAId()).orElse(null);
        RunEntity runB = runtimeRunRepository.findById(br.getRunBId()).orElse(null);
        if (runA == null || runB == null) {
            return;
        }

        boolean aFailed = runA.getStatus() == RunStatus.FAILED || runA.getStatus() == RunStatus.CANCELLED;
        boolean bFailed = runB.getStatus() == RunStatus.FAILED || runB.getStatus() == RunStatus.CANCELLED;
        if (aFailed || bFailed) {
            br.setStatus(BenchmarkStatus.FAILED);
            benchmarkRepository.saveRun(br);
            return;
        }

        boolean aWaiting = runA.getStatus() == RunStatus.WAITING_GATE;
        boolean bWaiting = runB.getStatus() == RunStatus.WAITING_GATE;

        if (aWaiting && bWaiting) {
            applyDiffs(br, runA, runB);
            br.setStatus(BenchmarkStatus.WAITING_COMPARISON);
            benchmarkRepository.saveRun(br);
        }
    }

    private void recomputeDiffs(BenchmarkRunEntity br) {
        if (br.getRunAId() == null || br.getRunBId() == null) {
            return;
        }
        RunEntity runA = runtimeRunRepository.findById(br.getRunAId()).orElse(null);
        RunEntity runB = runtimeRunRepository.findById(br.getRunBId()).orElse(null);
        if (runA == null || runB == null) {
            return;
        }
        applyDiffs(br, runA, runB);
        benchmarkRepository.saveRun(br);
    }

    private void applyDiffs(BenchmarkRunEntity br, RunEntity runA, RunEntity runB) {
        String diffA = diffService.computeGitDiff(runA);
        String diffB = diffService.computeGitDiff(runB);
        String diffOfDiffs = diffService.computeDiffOfDiffs(diffA, diffB);
        br.setDiffA(diffA);
        br.setDiffB(diffB);
        br.setDiffOfDiffs(diffOfDiffs);
    }

    private void approveRunGate(UUID runId, String actorUsername) {
        if (runId == null) {
            return;
        }
        gateInstanceRepository
                .findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, OPEN_GATE_STATUSES)
                .ifPresent(gate -> {
                    try {
                        gateDecisionService.approveGate(
                                gate.getId(),
                                new ApproveGateCommand(gate.getResourceVersion(), "Benchmark verdict submitted", List.of()),
                                BENCHMARK_SYSTEM_USER
                        );
                        executionCommandUseCase.dispatchProcessRunStep(runId);
                    } catch (Exception ex) {
                        log.warn("Could not approve gate {} for run {}: {}", gate.getId(), runId, ex.getMessage());
                    }
                });
    }

    private FlowModel buildFlow(
            UUID benchmarkRunId,
            String arm,
            String instruction,
            ArtifactType artifactType,
            String canonicalName,
            String codingAgent
    ) {
        List<String> skillRefs = new ArrayList<>();

        if (canonicalName != null) {
            skillRefs.add(canonicalName);
        }

        Map<String, HandlerConfig> aiNodeHandlers = new LinkedHashMap<>();
        aiNodeHandlers.put("on_success", HandlerConfig.builder().transition("approval_node").build());
        NodeModel aiNode = NodeModel.builder()
                .id("ai_node")
                .title("Benchmark Apply")
                .type("ai")
                .executionContext(List.of())
                .instruction(instruction)
                .routingType("static")
                .skillRefs(skillRefs.isEmpty() ? null : skillRefs)
                .handlers(aiNodeHandlers)
                .build();

        Map<String, HandlerConfig> approvalNodeHandlers = new LinkedHashMap<>();
        approvalNodeHandlers.put("on_approve", HandlerConfig.builder().transition("end_node").build());
        approvalNodeHandlers.put("on_rework", HandlerConfig.builder().transition("ai_node").build());
        NodeModel approvalNode = NodeModel.builder()
                .id("approval_node")
                .title("Benchmark Review")
                .type("human_approval")
                .executionContext(List.of())
                .allowedRoles(List.of("FLOW_CONFIGURATOR", "ADMIN"))
                .userInstructions("Benchmark comparison: review changes")
                .handlers(approvalNodeHandlers)
                .build();

        NodeModel terminalNode = NodeModel.builder()
                .id("end_node")
                .title("Benchmark Complete")
                .type("terminal")
                .executionContext(List.of())
                .build();

        return FlowModel.builder()
                .id("benchmark-" + benchmarkRunId + "-" + arm)
                .version("1.0")
                .title("Benchmark Flow " + arm.toUpperCase())
                .startNodeId("ai_node")
                .failureNodeId("end_node")
                .codingAgent(codingAgent)
                .nodes(List.of(aiNode, approvalNode, terminalNode))
                .build();
    }

    private String resolveArtifactCanonicalName(ArtifactType type, String artifactRef, UUID artifactVersionId) {
        String normalizedRef = normalizeOptional(artifactRef);
        log.debug("resolveArtifactCanonicalName: type={} artifactRef='{}' artifactVersionId={}", type, normalizedRef, artifactVersionId);
        if (normalizedRef == null) {
            throw new ValidationException("artifact_id is required");
        }
        SkillVersion skill;
        if (artifactVersionId != null) {
            skill = skillRepository.findById(artifactVersionId)
                    .orElseThrow(() -> new NotFoundException("SkillVersion not found: " + artifactVersionId));
        } else {
            skill = resolveSkillByReference(normalizedRef);
        }
        return skill.getCanonicalName();
    }

    private String resolveEffectiveCodingAgent(
            String requestedAgent,
            ArtifactType typeA,
            String artifactRefA,
            ArtifactType typeB,
            String artifactRefB
    ) {
        if (requestedAgent != null && !requestedAgent.isBlank()) {
            return requestedAgent.trim();
        }
        // Use a single coding agent for both benchmark arms.
        String agentA = resolveArtifactCodingAgent(typeA, artifactRefA);
        String agentB = resolveArtifactCodingAgent(typeB, artifactRefB);
        if (agentA != null && agentB != null && !agentA.equals(agentB)) {
            throw new ValidationException("artifact A and B must use the same coding_agent");
        }
        if (agentA != null) {
            return agentA;
        }
        if (agentB != null) {
            return agentB;
        }
        return "claude";
    }

    private String resolveArtifactCodingAgent(ArtifactType type, String artifactRef) {
        if (type == null || artifactRef == null) {
            return null;
        }
        SkillVersion skill = resolveSkillByReference(artifactRef);
        return skill.getCodingAgent() == null ? null : skill.getCodingAgent().name().toLowerCase(Locale.ROOT);
    }

    private SkillVersion resolveSkillByReference(String artifactRef) {
        var byId = skillRepository.findFirstBySkillIdAndStatusOrderBySavedAtDesc(artifactRef, SkillStatus.PUBLISHED)
                .or(() -> skillRepository.findFirstBySkillIdAndStatusOrderBySavedAtDesc(artifactRef, SkillStatus.DRAFT));
        if (byId.isPresent()) {
            return byId.get();
        }

        var byCanonical = skillRepository.findFirstByCanonicalNameAndStatus(artifactRef, SkillStatus.PUBLISHED)
                .or(() -> skillRepository.findFirstByCanonicalNameAndStatus(artifactRef, SkillStatus.DRAFT))
                .or(() -> skillRepository.findFirstByCanonicalName(artifactRef));
        if (byCanonical.isPresent()) {
            return byCanonical.get();
        }

        throw new NotFoundException("Skill not found in catalog: " + artifactRef);
    }

    private ArtifactType parseArtifactType(String value) {
        if (value == null || value.isBlank()) {
            throw new ValidationException("artifact_type is required (SKILL)");
        }
        try {
            return ArtifactType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid artifact_type: " + value + " (expected SKILL)");
        }
    }

    private String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private BenchmarkVerdict parseVerdict(String value) {
        if (value == null || value.isBlank()) {
            throw new ValidationException("verdict is required");
        }
        try {
            return BenchmarkVerdict.valueOf(value.toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid verdict: " + value);
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.copy()
                    .setSerializationInclusion(JsonInclude.Include.NON_NULL)
                    .writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            throw new RuntimeException("Failed to serialize to JSON", ex);
        }
    }

    private String modelResolutionJson(RunModelResolution resolution) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("version", 1);
        metadata.put("selected_model", resolution.selectedModel());
        metadata.put("available_models", resolution.availableModelIds());
        metadata.put("defaulted_node_ids", resolution.defaultedNodeIds());
        metadata.put("replacements", resolution.replacements());
        metadata.put("confirmation", resolution.confirmation().name().toLowerCase(Locale.ROOT));
        return toJson(metadata);
    }
}
