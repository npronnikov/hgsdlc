package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceManifest;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Publishes the result of workspace preparation under the durable Run owner fence. */
@Service
@RequiredArgsConstructor
public class OwnedRunWorkspaceTxService {
    private final RunWorkerQueueRepository workerQueue;
    private final ExecutionRunRepository runRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final JsonPayloads jsonPayloads;
    private final ClockPort clockPort;
    private final AuditTxService audit;
    private final AfterCommitHookDispatcher hookDispatcher;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean publishWorkspaceReady(RunWork work, RunWorkspaceManifest manifest) {
        return publishWorkspaceReadyInTransaction(work, manifest);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean publishBenchmarkWorkspaceReady(RunWork work, RunWorkspaceManifest manifest) {
        return publishWorkspaceReadyInTransaction(work, manifest);
    }

    @Transactional
    public boolean failOwnedWorkspacePreparation(RunWork work, String errorCode, String message) {
        if (!workerQueue.lockForTransition(work, RunStatus.CREATED)) {
            return false;
        }
        RunEntity run = getRun(work.runId());
        run.markExecutionFailed(errorCode, message, clockPort.now());
        runRepository.save(run);
        RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);
        audit.appendAuditInCurrentTransaction(run.getId(), null, null, AuditEvent.RUN_FAILED, ActorType.SYSTEM,
                "runtime", Map.of("error_code", errorCode, "error_message", message), clockPort.now());
        hookDispatcher.dispatch(run.getId(), WebhookEvent.RUN_FAILED);
        return true;
    }

    private boolean publishWorkspaceReadyInTransaction(RunWork work, RunWorkspaceManifest manifest) {
        var checkout = manifest.checkout();
        if (manifest.schemaVersion() != 1 || checkout.schemaVersion() != 1
                || !work.runId().equals(checkout.runId()) || !work.workerId().equals(checkout.workerId())) {
            throw new ConflictException("Workspace manifest does not describe the assigned Run");
        }
        if (!workerQueue.lockForTransition(work, RunStatus.CREATED)) {
            return false;
        }
        RunEntity run = getRun(work.runId());
        var repositories = runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId());
        var aliases = repositories.stream().map(RunRepositoryEntity::getAlias)
                .collect(Collectors.toSet());
        if (aliases.isEmpty() || !aliases.equals(checkout.baseShas().keySet())) {
            throw new ConflictException("Workspace manifest does not describe all selected repositories");
        }
        for (var repository : repositories) {
            String sha = checkout.baseShas().get(repository.getAlias());
            if (repository.getBaseHeadSha() == null) {
                runRepositoryRepository.recordBaseHeadSha(run.getId(), repository.getAlias(), sha);
            } else if (!repository.getBaseHeadSha().equals(sha)) {
                throw new ConflictException("Workspace checkout conflicts with the recorded base SHA");
            }
        }
        run.setContextFileManifestJson(jsonPayloads.toJson(manifest.contextPaths()));
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedAt(clockPort.now());
        runRepository.save(run);
        RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);
        audit.appendAuditInCurrentTransaction(run.getId(), null, null, "workspace_prepared", ActorType.SYSTEM,
                "runtime", jsonPayloads.mapOf("workspace_root", run.getWorkspaceRoot(), "worker_id", work.workerId()),
                clockPort.now());
        return true;
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }
}
