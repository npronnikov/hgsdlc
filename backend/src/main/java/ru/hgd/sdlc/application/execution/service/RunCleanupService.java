package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class RunCleanupService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final GateChatStore gateChatStore;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final ProjectRepository projectRepository;
    private final WebhookRepository webhookRepository;
    private final BenchSuiteRepository benchSuiteRepository;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final ClockPort clockPort;

    public RunCleanupService(
            ExecutionRunRepository runRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            GateChatStore gateChatStore,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            ExecutionAuditEventRepository auditEventRepository,
            ExecutionRunScheduleRepository runScheduleRepository,
            RunRepositoryRepository runRepositoryRepository,
            ProjectRepository projectRepository,
            WebhookRepository webhookRepository,
            BenchSuiteRepository benchSuiteRepository,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            ClockPort clockPort
    ) {
        this.runRepository = runRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.gateChatStore = gateChatStore;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.auditEventRepository = auditEventRepository;
        this.runScheduleRepository = runScheduleRepository;
        this.runRepositoryRepository = runRepositoryRepository;
        this.projectRepository = projectRepository;
        this.webhookRepository = webhookRepository;
        this.benchSuiteRepository = benchSuiteRepository;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.clockPort = clockPort;
    }

    @Transactional
    public PurgeRunsBeforeResult purgeRunsBefore(PurgeRunsBeforeCommand command) {
        if (command == null || command.deleteBefore() == null) {
            throw new ValidationException("delete_before is required");
        }

        List<RunEntity> candidateRuns = runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(command.deleteBefore());
        // раны, на которые ссылаются клетки бенчмарка (run_id/judge_run_id без FK), не трогаем:
        // иначе активные клетки ловят run_missing, а завершённые сюиты — висящие ссылки-404
        Set<UUID> benchReferenced = benchSuiteRepository.findReferencedRunIds();
        if (!benchReferenced.isEmpty()) {
            candidateRuns = candidateRuns.stream()
                    .filter(run -> !benchReferenced.contains(run.getId()))
                    .toList();
        }
        List<UUID> runIds = candidateRuns.stream().map(RunEntity::getId).toList();
        List<GateInstanceEntity> gates = runIds.isEmpty()
                ? List.of()
                : gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(runIds);
        List<UUID> gateIds = gates.stream().map(GateInstanceEntity::getId).toList();
        List<RunScheduleEntity> schedules = runIds.isEmpty()
                ? List.of()
                : runScheduleRepository.findByLastRunIdIn(runIds);
        List<Project> projects = runIds.isEmpty()
                ? List.of()
                : projectRepository.findByLastRunIdIn(runIds);
        List<Path> workspaceDirectories = resolveWorkspaceDirectories(candidateRuns);

        PurgeRunsBeforeResult result = new PurgeRunsBeforeResult(
                candidateRuns.size(),
                workspaceDirectories.size()
        );
        if (command.dryRun() || runIds.isEmpty()) {
            return result;
        }

        Instant now = clockPort.now();
        clearRunReferences(schedules, projects, now);
        if (!gateIds.isEmpty()) {
            gateChatStore.deleteByGateIds(gateIds);
        }
        webhookRepository.deleteRunDataByRunIds(runIds);
        auditEventRepository.deleteByRunIdIn(runIds);
        artifactVersionRepository.deleteByRunIdIn(runIds);
        gateInstanceRepository.deleteByRunIdIn(runIds);
        nodeExecutionRepository.deleteByRunIdIn(runIds);
        runRepositoryRepository.deleteByRunIdIn(runIds);
        runRepository.deleteByIdIn(runIds);
        deleteDirectories(workspaceDirectories);
        return result;
    }

    private void clearRunReferences(List<RunScheduleEntity> schedules, List<Project> projects, Instant now) {
        if (!schedules.isEmpty()) {
            for (RunScheduleEntity schedule : schedules) {
                schedule.setLastRunId(null);
                schedule.setLastRunStatus(null);
                schedule.setUpdatedAt(now);
            }
            runScheduleRepository.saveAll(schedules);
        }
        if (!projects.isEmpty()) {
            for (Project project : projects) {
                project.setLastRunId(null);
                project.setUpdatedAt(now);
            }
            projectRepository.saveAll(projects);
        }
    }

    private List<Path> resolveWorkspaceDirectories(List<RunEntity> runs) {
        Map<Path, Boolean> unique = new LinkedHashMap<>();
        for (RunEntity run : runs) {
            Path path = runWorkspacePaths.resolveRunWorkspaceRoot(run);
            if (path != null && workspacePort.exists(path) && workspacePort.isDirectory(path)) {
                unique.put(path, Boolean.TRUE);
            }
        }
        return List.copyOf(unique.keySet());
    }

    private void deleteDirectories(Collection<Path> directories) {
        for (Path directory : directories) {
            try {
                if (!workspacePort.exists(directory)) {
                    continue;
                }
                if (!workspacePort.isDirectory(directory)) {
                    workspacePort.deleteIfExists(directory);
                    continue;
                }
                for (Path descendant : workspacePort.listDescendantsReverse(directory)) {
                    workspacePort.deleteIfExists(descendant);
                }
                workspacePort.deleteIfExists(directory);
            } catch (IOException ex) {
                throw new ValidationException("Failed to delete workspace directory: " + directory);
            }
        }
    }
}
