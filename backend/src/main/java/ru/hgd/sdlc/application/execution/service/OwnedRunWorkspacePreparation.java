package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.NodeFailureException;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceManifest;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Optional;

@Service
@Slf4j
@RequiredArgsConstructor
public class OwnedRunWorkspacePreparation {
    private static final int MAX_PREPARATION_ATTEMPTS = 3;

    private final RunWorkerQueueRepository queue;
    private final ExecutionRunRepository runs;
    private final OwnedRunCreationRepository inputs;
    private final RunUserFilePreparation filePreparation;
    private final RunUserFileService files;
    private final RunWorkspacePaths paths;
    private final RunWorkspaceBootstrap bootstrap;
    private final RunStateTxService state;
    private final RunWorkspaceCleanupService cleanup;

    /** Executed with the dispatcher's writer registration and outside any mutation transaction. */
    public boolean prepare(RunWork work) {
        if (!isCurrentCreated(work)) {
            return false;
        }
        reclaimLowDiskSpace();
        var run = runs.findById(work.runId()).orElseThrow();
        var launchInputs = inputs.findLaunchInputs(work.runId());
        RunWorkspaceManifest manifest;
        for (int attempt = 1; ; attempt++) {
            if (!isCurrentCreated(work)) {
                return false;
            }
            try {
                manifest = prepareWorkspace(work, run, launchInputs);
                break;
            } catch (NodeFailureException | ValidationException failure) {
                // Git and filesystem operations can fail temporarily. Each attempt reuses the Run's durable pins.
                if (attempt == MAX_PREPARATION_ATTEMPTS) {
                    String errorCode = failure instanceof NodeFailureException nodeFailure
                            ? nodeFailure.getErrorCode() : "WORKSPACE_PREPARATION_FAILED";
                    state.failOwnedWorkspacePreparation(work, errorCode, failure.getMessage());
                    return false;
                }
            }
        }
        try {
            return state.publishWorkspaceReady(work, manifest);
        } catch (RuntimeException failure) {
            // The commit acknowledgement can be lost. Read the primary before retrying or advancing.
            Optional<OwnedRun> latest;
            try {
                latest = owned(work);
            } catch (RuntimeException readFailure) {
                failure.addSuppressed(readFailure);
                throw failure;
            }
            var committed = latest.filter(row -> row.status() == RunStatus.QUEUED
                    && row.fence().resourceVersion() == work.resourceVersion() + 1);
            if (committed.isEmpty()) {
                throw failure;
            }
            requireInitialReady(committed.get().fence());
            return true;
        }
    }

    private RunWorkspaceManifest prepareWorkspace(RunWork work, RunEntity run,
            List<OwnedRunCreationRepository.LaunchInput> launchInputs) {
        var preparedFiles = filePreparation.prepareRunInputs(launchInputs);
        var plan = bootstrap.prepareCheckoutPlan(work, run);
        bootstrap.checkoutFromPlan(work, run, plan);
        var contextPaths = files.materializeRunInputs(paths.resolveRunWorkspaceRoot(run), preparedFiles).stream()
                .flatMap(file -> file.entries().stream()).toList();
        return bootstrap.completeOwnedWorkspace(work, run, plan, contextPaths);
    }

    private boolean isCurrentCreated(RunWork work) {
        return owned(work).filter(row -> row.status() == RunStatus.CREATED && row.fence().equals(work)).isPresent();
    }

    public void requireInitialReady(RunWork work) {
        if (owned(work).filter(row -> row.status() == RunStatus.QUEUED && row.fence().equals(work)).isEmpty()) {
            throw new NodeFailureException("WORKSPACE_NOT_READY", "Run is no longer queued for this worker");
        }
        var run = runs.findById(work.runId()).orElseThrow();
        if (run.getStartedAt() == null && work.attemptId() == null) {
            bootstrap.requireOwnedWorkspaceReady(work, run);
        }
    }

    private void reclaimLowDiskSpace() {
        try {
            cleanup.cleanupWorkspacesIfLowDisk("prelaunch");
        } catch (RuntimeException failure) {
            log.warn("owned_prelaunch_workspace_retention_failed", failure);
        }
    }

    private Optional<OwnedRun> owned(RunWork work) {
        return queue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId());
    }
}
