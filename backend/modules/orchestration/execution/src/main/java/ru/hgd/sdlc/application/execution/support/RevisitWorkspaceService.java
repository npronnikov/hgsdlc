package ru.hgd.sdlc.application.execution.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.support.CheckpointAudit.RepositoryEvidence;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint.RepositoryCheckpoint;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

@Service
public class RevisitWorkspaceService {
    private static final RevisitProgress LOCAL_REVISIT = new RevisitProgress(() -> true, (alias, sha) -> {});

    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final JsonPayloads jsonPayloads;
    private final AuditTxService auditTxService;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final CurrentRunLineService currentRunLineService;
    private final ExecutionAuditEventRepository auditEventRepository;

    @Autowired
    public RevisitWorkspaceService(
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            JsonPayloads jsonPayloads,
            AuditTxService auditTxService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            CurrentRunLineService currentRunLineService,
            ExecutionAuditEventRepository auditEventRepository
    ) {
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.jsonPayloads = jsonPayloads;
        this.auditTxService = auditTxService;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.currentRunLineService = currentRunLineService;
        this.auditEventRepository = auditEventRepository;
    }

    public RevisitWorkspaceService(ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunGitCommandRunner gitCommandRunner, RunWorkspacePaths runWorkspacePaths,
            JsonPayloads jsonPayloads, AuditTxService auditTxService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            CurrentRunLineService currentRunLineService) {
        this(nodeExecutionRepository, gitCommandRunner, runWorkspacePaths, jsonPayloads,
                auditTxService, runRepositoryWorkspaceService, currentRunLineService, null);
    }

    public RevisitWorkspaceService(ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunGitCommandRunner gitCommandRunner, RunWorkspacePaths runWorkspacePaths,
            JsonPayloads jsonPayloads, AuditTxService auditTxService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService) {
        this(nodeExecutionRepository, gitCommandRunner, runWorkspacePaths, jsonPayloads,
                auditTxService, runRepositoryWorkspaceService, null, null);
    }

    public RevisitWorkspaceResult apply(
            RunEntity run,
            UUID sourceNodeExecutionId,
            String targetNodeId,
            boolean keepChanges
    ) {
        NodeExecutionEntity targetExecution = selectTarget(run, targetNodeId);
        if (run.usesPerAttemptCheckpoints()) {
            return applyPerAttempt(run, targetExecution, sourceNodeExecutionId, targetNodeId, keepChanges);
        }
        return rollbackToExecution(run, targetExecution, sourceNodeExecutionId, targetNodeId, keepChanges);
    }

    public PreparedRevisit prepareRevisit(
            RunEntity run,
            UUID sourceNodeExecutionId,
            String targetNodeId,
            boolean keepChanges
    ) {
        NodeExecutionEntity targetExecution = selectTarget(run, targetNodeId);
        if (run.usesPerAttemptCheckpoints()) {
            return preparePerAttempt(run, targetExecution, sourceNodeExecutionId, targetNodeId, keepChanges, null);
        }
        return prepareRollbackToExecution(run, targetExecution, sourceNodeExecutionId, targetNodeId, keepChanges);
    }

    /** Prepares an owner transition while its source attempt is still running. */
    public PreparedRevisit prepareOwnedRevisit(RunEntity run, UUID sourceExecutionId, String targetNodeId,
            boolean keepChanges) {
        if (!run.usesPerAttemptCheckpoints()) {
            throw new ConflictException("Per-attempt checkpoint is required");
        }
        var source = nodeExecutionRepository.findByIdAndRunId(sourceExecutionId, run.getId())
                .orElseThrow(() -> new ConflictException("Revisit source is not in this run"));
        if (source.getStatus() != NodeExecutionStatus.RUNNING || !source.getNodeId().equals(run.getCurrentNodeId())
                || !Boolean.TRUE.equals(source.getCurrentLine())) {
            throw new ConflictException("Revisit source is no longer the running attempt");
        }
        boolean selfRevisit = targetNodeId.equals(source.getNodeId());
        var target = selfRevisit ? source : selectTarget(run, targetNodeId);
        var frozen = freezeCheckpoint(run, target, targetNodeId, keepChanges);
        return preparePerAttempt(run, target, sourceExecutionId, targetNodeId, keepChanges, frozen,
                selfRevisit ? NodeExecutionStatus.RUNNING : NodeExecutionStatus.SUCCEEDED);
    }

    /** Input closure owns a transaction; restore audit must join its run/gate locks. */
    public PreparedRevisit prepareInputGateRework(RunEntity run, UUID sourceNodeExecutionId,
            String targetNodeId, boolean keepChanges) {
        NodeExecutionEntity target = selectTarget(run, targetNodeId);
        if (run.usesPerAttemptCheckpoints()) {
            return preparePerAttempt(run, target, sourceNodeExecutionId, targetNodeId, keepChanges, null);
        }
        return prepareRollbackToExecution(run, target, sourceNodeExecutionId, targetNodeId, keepChanges, null, true);
    }

    /** Freeze the checkpoint identity before the gate reservation commits; this only reads Git. */
    public RevisitCheckpoint freezeRevisit(RunEntity run, String targetNodeId, boolean keepChanges) {
        var target = selectTarget(run, targetNodeId);
        return freezeCheckpoint(run, target, targetNodeId, keepChanges);
    }

    /** Verify an exact active attempt without choosing a newer attempt or changing project files. */
    public RevisitCheckpoint verifyCheckpoint(RunEntity run, UUID executionId) {
        var target = requireCheckpointTarget(run, executionId);
        RevisitCheckpoint frozen = freezeCheckpoint(run, target, target.getNodeId(), false);
        verifyFrozenRepositories(run, target.getNodeId(), frozen, false);
        return frozen;
    }

    /** Check eligibility on the owner while leaving the Run's writer admission untouched. */
    public void verifyCheckpointForOptions(RunEntity run, UUID executionId) {
        var target = requireCheckpointTarget(run, executionId);
        freezeCheckpoint(run, target, target.getNodeId(), false, true);
    }

    private NodeExecutionEntity requireCheckpointTarget(RunEntity run, UUID executionId) {
        if (!run.usesPerAttemptCheckpoints()) {
            throw new ConflictException("Per-attempt checkpoint is required");
        }
        NodeExecutionEntity target = nodeExecutionRepository.findByIdAndRunId(executionId, run.getId())
                .orElseThrow(() -> new ConflictException("Checkpoint execution is not in this run"));
        if (!Boolean.TRUE.equals(target.getCurrentLine())) {
            throw new ConflictException("Checkpoint execution is not in the current line");
        }
        requireWorkspace(run);
        return target;
    }

    /** Verifies and restores the retry checkpoint while the caller owns the Run's writer registration. */
    public RevisitCheckpoint restoreOwnedRetry(RunEntity run, UUID attemptId) {
        var checkpoint = verifyCheckpoint(run, attemptId);
        restoreCheckpoint(run, checkpoint);
        return checkpoint;
    }

    /** Restore only the frozen checkpoint. The caller owns the durable intent and DB transition. */
    public List<java.util.Map<String, Object>> restoreCheckpoint(RunEntity run, RevisitCheckpoint frozen) {
        if (!run.usesPerAttemptCheckpoints()) {
            throw new ConflictException("Per-attempt checkpoint is required");
        }
        NodeExecutionEntity target = nodeExecutionRepository.findByIdAndRunId(frozen.executionId(), run.getId())
                .orElseThrow(() -> new ConflictException("Frozen checkpoint execution is not in this run"));
        if (!Boolean.TRUE.equals(target.getCurrentLine())
                || !target.getNodeId().equals(frozen.targetNodeId())
                || target.getResourceVersion() != frozen.version()
                || !java.util.Objects.equals(target.getPreAttemptSha(), frozen.preAttemptSha())
                || !java.util.Objects.equals(target.getCheckpointRef(), frozen.checkpointRef())) {
            throw new ConflictException("Frozen checkpoint execution changed");
        }
        requireWorkspace(run);
        verifyFrozenRepositories(run, target.getNodeId(), frozen, false);
        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime/revisit-reset");
        return restoreRepositoriesFromCheckpoint(run, target, frozen.preAttemptSha(), frozen.checkpointRef(),
                operationRoot, target.getNodeId(), frozen);
    }

    public void requireWorkspace(RunEntity run) {
        if (!Files.isDirectory(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            throw new ConflictException("WORKSPACE_MISSING: run workspace is absent");
        }
        for (var repository : runRepositoryWorkspaceService.repositoriesForRun(run)) {
            if (!Files.isDirectory(repository.root())) {
                throw new ConflictException("WORKSPACE_MISSING: repository is absent: " + repository.alias());
            }
        }
    }

    private RevisitCheckpoint freezeCheckpoint(RunEntity run, NodeExecutionEntity target,
            String targetNodeId, boolean keepChanges) {
        return freezeCheckpoint(run, target, targetNodeId, keepChanges, false);
    }

    private RevisitCheckpoint freezeCheckpoint(RunEntity run, NodeExecutionEntity target,
            String targetNodeId, boolean keepChanges, boolean readOnly) {
        var checkpoints = new ArrayList<RepositoryCheckpoint>();
        if (run.usesPerAttemptCheckpoints() || !keepChanges) {
            String primarySha = TextUtil.trimToNull(target.getPreAttemptSha());
            if (primarySha == null || (run.usesPerAttemptCheckpoints() && TextUtil.trimToNull(target.getCheckpointRef()) == null)) {
                throw run.usesPerAttemptCheckpoints()
                        ? new ConflictException("PRE_ATTEMPT_SHA_NOT_FOUND: target checkpoint is missing")
                        : new ValidationException("PRE_ATTEMPT_SHA_NOT_FOUND: target checkpoint is missing");
            }
            var repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
            var checkpointEvidence = run.usesPerAttemptCheckpoints() && !repositories.isEmpty()
                    ? CheckpointAudit.read(auditEventRepository, jsonPayloads, run.getId(), target.getId())
                    : java.util.Map.<String, RepositoryEvidence>of();
            for (var repository : repositories) {
                String ref = checkpointRefFor(run, target, repository, target.getCheckpointRef());
                RepositoryEvidence expected = checkpointEvidence.get(repository.alias());
                if (run.usesPerAttemptCheckpoints() && (expected == null
                        || !ref.equals(expected.ref())
                        || (repository == repositories.getFirst() && !primarySha.equals(expected.sha())))) {
                    throw new ConflictException("Checkpoint audit does not match repository: " + repository.alias());
                }
                String requested = run.usesPerAttemptCheckpoints() ? ref
                        : repository == repositories.getFirst() ? primarySha : ref;
                Path logs = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                        .resolve(".runtime/revisit-reset").resolve(repository.alias());
                if (keepChanges) {
                    ensureStillOnWorkBranch(run, primarySha, repository.root(), logs, targetNodeId);
                } else if (readOnly) {
                    var branch = readCheckpointGit(() -> gitCommandRunner.readWorkBranch(repository.root()));
                    planBranchSwitch(run, repository, branch, primarySha, targetNodeId);
                }
                var resolved = readOnly
                        ? readCheckpointGit(() -> gitCommandRunner.readCheckpointCommit(repository.root(), requested))
                        : runGitCommand(run, List.of("git", "rev-parse", "--verify", requested + "^{commit}"),
                                repository.root(), logs.resolve("freeze.stdout.log"), logs.resolve("freeze.stderr.log"));
                if (run.usesPerAttemptCheckpoints() && (resolved.exitCode() != 0
                        || !expected.sha().equals(resolved.stdout().trim()))) {
                    throw new ConflictException("Frozen revisit checkpoint ref is missing or changed: " + ref);
                }
                ensureCommandSuccess("resolve checkpoint", primarySha, targetNodeId, resolved);
                checkpoints.add(new RepositoryCheckpoint(repository.alias(), resolved.stdout().trim(), ref, repository.root().toString()));
            }
        }
        return new RevisitCheckpoint(target.getId(), target.getResourceVersion(), targetNodeId,
                target.getPreAttemptSha(), target.getCheckpointRef(), List.copyOf(checkpoints));
    }

    /** Durable gate path: verify frozen DB/checkpoint input and leave all audits to the final transition transaction. */
    public PreparedRevisit prepareRevisit(RunEntity run, UUID sourceNodeExecutionId, String targetNodeId,
            boolean keepChanges, RevisitCheckpoint frozen) {
        return prepareRevisit(run, sourceNodeExecutionId, targetNodeId, keepChanges, frozen, LOCAL_REVISIT);
    }

    public PreparedRevisit prepareOwnedRevisit(RunEntity run, UUID sourceNodeExecutionId, String targetNodeId,
            boolean keepChanges, RevisitCheckpoint frozen, RevisitProgress progress) {
        if (!run.usesPerAttemptCheckpoints() || frozen == null) {
            throw new ConflictException("The accepted rework checkpoint is missing");
        }
        requireCurrentRevisit(progress.current());
        return prepareRevisit(run, sourceNodeExecutionId, targetNodeId, keepChanges, frozen, progress);
    }

    private PreparedRevisit prepareRevisit(RunEntity run, UUID sourceNodeExecutionId, String targetNodeId,
            boolean keepChanges, RevisitCheckpoint frozen, RevisitProgress progress) {
        if (frozen == null) return prepareRevisit(run, sourceNodeExecutionId, targetNodeId, keepChanges);
        var target = nodeExecutionRepository.findById(frozen.executionId())
                .orElseThrow(() -> new ru.hgd.sdlc.domain.shared.ConflictException("Frozen checkpoint execution is missing"));
        if (!run.getId().equals(target.getRunId()) || !targetNodeId.equals(frozen.targetNodeId())
                || !targetNodeId.equals(target.getNodeId()) || target.getResourceVersion() != frozen.version()
                || !java.util.Objects.equals(target.getPreAttemptSha(), frozen.preAttemptSha())
                || !java.util.Objects.equals(target.getCheckpointRef(), frozen.checkpointRef())) {
            throw new ru.hgd.sdlc.domain.shared.ConflictException("Frozen revisit checkpoint changed");
        }
        if (run.usesPerAttemptCheckpoints()) {
            if (target.getStatus() != ru.hgd.sdlc.domain.execution.NodeExecutionStatus.SUCCEEDED
                    || !Boolean.TRUE.equals(target.getCurrentLine())) {
                throw new ConflictException("Frozen revisit target is no longer active and successful");
            }
            return preparePerAttempt(run, target, sourceNodeExecutionId, targetNodeId, keepChanges, frozen,
                    NodeExecutionStatus.SUCCEEDED, progress);
        }
        return prepareRollbackToExecution(run, target, sourceNodeExecutionId, targetNodeId, keepChanges, frozen);
    }

    private NodeExecutionEntity selectTarget(RunEntity run, String targetNodeId) {
        if (run.usesPerAttemptCheckpoints()) {
            return (currentRunLineService == null
                    ? nodeExecutionRepository.findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(
                            run.getId(), targetNodeId, ru.hgd.sdlc.domain.execution.NodeExecutionStatus.SUCCEEDED)
                    : currentRunLineService.latestActiveSucceeded(run.getId(), targetNodeId))
                    .orElseThrow(() -> new ConflictException("No active successful revisit target: " + targetNodeId));
        }
        return nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), targetNodeId)
                .orElseThrow(() -> new ValidationException(
                        "PRE_ATTEMPT_SHA_NOT_FOUND: execution not found for node " + targetNodeId));
    }

    public RevisitWorkspaceResult rollbackFailedExecution(RunEntity run, UUID failedExecutionId) {
        NodeExecutionEntity failedExecution = nodeExecutionRepository.findById(failedExecutionId)
                .orElseThrow(() -> new ValidationException("Failed execution not found: " + failedExecutionId));
        if (run.usesPerAttemptCheckpoints() && (!run.getId().equals(failedExecution.getRunId())
                || failedExecution.getStatus() != ru.hgd.sdlc.domain.execution.NodeExecutionStatus.FAILED
                || !Boolean.TRUE.equals(failedExecution.getCurrentLine()))) {
            throw new ConflictException("Failed execution is not active in this run");
        }
        String nodeKind = TextUtil.normalize(failedExecution.getNodeKind());
        if (!"ai".equals(nodeKind) && !"command".equals(nodeKind)) {
            throw new ValidationException("Manual retry rollback requires AI or command execution");
        }
        if (run.usesPerAttemptCheckpoints()) {
            RevisitCheckpoint frozen = freezeCheckpoint(run, failedExecution, failedExecution.getNodeId(), false);
            verifyFrozenRepositories(run, failedExecution.getNodeId(), frozen, false);
            Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                    .resolve(".runtime/revisit-reset");
            List<java.util.Map<String, Object>> restored = restoreRepositoriesFromCheckpoint(run, failedExecution,
                    frozen.preAttemptSha(), frozen.checkpointRef(), operationRoot, failedExecution.getNodeId(), frozen);
            appendRestoreAudit(run, failedExecutionId, failedExecution.getNodeId(), restored);
            return new RevisitWorkspaceResult(frozen.preAttemptSha(), frozen.checkpointRef(), List.of(), List.of());
        }
        return rollbackToExecution(run, failedExecution, failedExecutionId, failedExecution.getNodeId(), false);
    }

    private RevisitWorkspaceResult applyPerAttempt(RunEntity run, NodeExecutionEntity target,
            UUID sourceExecutionId, String targetNodeId, boolean keepChanges) {
        RevisitCheckpoint frozen = freezeRevisit(run, targetNodeId, keepChanges);
        if (!target.getId().equals(frozen.executionId())) {
            throw new ConflictException("Revisit target changed before restore");
        }
        PreparedRevisit prepared = preparePerAttempt(run, target, sourceExecutionId, targetNodeId,
                keepChanges, frozen);
        return new RevisitWorkspaceResult(prepared.preAttemptSha(), prepared.checkpointRef(),
                List.of(), List.of(), prepared.selection());
    }

    private PreparedRevisit preparePerAttempt(RunEntity run, NodeExecutionEntity target,
            UUID sourceExecutionId, String targetNodeId, boolean keepChanges, RevisitCheckpoint frozen) {
        return preparePerAttempt(run, target, sourceExecutionId, targetNodeId, keepChanges, frozen,
                NodeExecutionStatus.SUCCEEDED);
    }

    private PreparedRevisit preparePerAttempt(RunEntity run, NodeExecutionEntity target,
            UUID sourceExecutionId, String targetNodeId, boolean keepChanges, RevisitCheckpoint frozen,
            NodeExecutionStatus expectedTargetStatus) {
        return preparePerAttempt(run, target, sourceExecutionId, targetNodeId, keepChanges, frozen, expectedTargetStatus,
                LOCAL_REVISIT);
    }

    private PreparedRevisit preparePerAttempt(RunEntity run, NodeExecutionEntity target, UUID sourceExecutionId,
            String targetNodeId, boolean keepChanges, RevisitCheckpoint frozen, NodeExecutionStatus expectedTargetStatus,
            RevisitProgress progress) {
        if (target.getStatus() != expectedTargetStatus || !Boolean.TRUE.equals(target.getCurrentLine())) {
            throw new ConflictException("Revisit target is no longer active in the expected state");
        }
        if (TextUtil.trimToNull(target.getPreAttemptSha()) == null
                || TextUtil.trimToNull(target.getCheckpointRef()) == null) {
            throw new ConflictException("PRE_ATTEMPT_SHA_NOT_FOUND: target checkpoint is missing");
        }
        List<UUID> excludedIds = currentRunLineService.activeSuffixInclusive(run.getId(),
                target.getId(), sourceExecutionId);
        if (frozen == null) frozen = freezeRevisit(run, targetNodeId, keepChanges);
        if (!target.getId().equals(frozen.executionId()) || target.getResourceVersion() != frozen.version()) {
            throw new ConflictException("Revisit target changed before restore");
        }
        verifyFrozenRepositories(run, targetNodeId, frozen, keepChanges);
        requireCurrentRevisit(progress.current());
        RevisitSelection selection = new RevisitSelection(target.getId(), target.getResourceVersion(),
                excludedIds, frozen.repositories());
        if (!keepChanges) {
            Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                    .resolve(".runtime/revisit-reset");
            restoreRepositoriesFromCheckpoint(run, target, target.getPreAttemptSha(),
                    target.getCheckpointRef(), operationRoot, targetNodeId, frozen, progress);
        }
        return new PreparedRevisit(target.getPreAttemptSha(), target.getCheckpointRef(),
                List.of(), List.of(), selection);
    }

    private void verifyFrozenRepositories(RunEntity run, String targetNodeId, RevisitCheckpoint frozen,
            boolean keepChanges) {
        var evidence = CheckpointAudit.read(auditEventRepository, jsonPayloads, run.getId(), frozen.executionId());
        if (runRepositoryWorkspaceService.repositoriesForRun(run).size() != frozen.repositories().size()) {
            throw new ConflictException("Selected repositories changed after checkpoint freeze");
        }
        for (var expected : frozen.repositories()) {
            RepositoryEvidence recorded = evidence.get(expected.alias());
            if (recorded == null || !expected.commitSha().equals(recorded.sha())
                    || !expected.checkpointRef().equals(recorded.ref())) {
                throw new ConflictException("Frozen repository checkpoint differs from audit: " + expected.alias());
            }
            var repository = runRepositoryWorkspaceService.repositoriesForRun(run).stream()
                    .filter(item -> item.alias().equals(expected.alias())).findFirst()
                    .orElseThrow(() -> new ConflictException("Frozen repository is missing"));
            if (!repository.root().toString().equals(expected.projectRoot())) {
                throw new ConflictException("Frozen repository moved");
            }
            Path logs = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                    .resolve(".runtime/revisit-reset").resolve(repository.alias());

            if (keepChanges) {
                ensureStillOnWorkBranch(run, expected.commitSha(), repository.root(), logs, targetNodeId);
            }
            var resolved = runGitCommand(run, List.of("git", "rev-parse", "--verify",
                    expected.checkpointRef() + "^{commit}"), repository.root(),
                    logs.resolve("prepare-verify.stdout.log"), logs.resolve("prepare-verify.stderr.log"));
            if (resolved.exitCode() != 0 || !expected.commitSha().equals(resolved.stdout().trim())) {
                throw new ConflictException("Frozen repository checkpoint changed: " + expected.alias());
            }
        }
    }

    private RevisitWorkspaceResult rollbackToExecution(
            RunEntity run,
            NodeExecutionEntity targetExecution,
            UUID sourceNodeExecutionId,
            String targetNodeId,
            boolean keepChanges
    ) {
        if (keepChanges) {
            return new RevisitWorkspaceResult(null, null, List.of(), List.of());
        }
        String preAttemptSha = TextUtil.trimToNull(targetExecution.getPreAttemptSha());
        String checkpointRef = TextUtil.trimToNull(targetExecution.getCheckpointRef());
        if (preAttemptSha == null) {
            throw new ValidationException(
                    "PRE_ATTEMPT_SHA_NOT_FOUND: pre-attempt checkpoint is missing for node " + targetNodeId
            );
        }

        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("revisit-reset");

        List<java.util.Map<String, Object>> restoredRepositories = restoreRepositoriesFromCheckpoint(
                run, targetExecution, preAttemptSha, checkpointRef, operationRoot, targetNodeId);

        List<NodeExecutionEntity> downstreamExecutions = findDownstreamExecutions(
                run.getId(),
                targetExecution.getId(),
                sourceNodeExecutionId
        );
        Set<String> invalidatedNodeIds = new LinkedHashSet<>();
        List<UUID> invalidatedExecutionIds = new ArrayList<>();
        if (!downstreamExecutions.isEmpty()) {
            for (NodeExecutionEntity downstreamExecution : downstreamExecutions) {
                deleteDownstreamCheckpointRefs(run, downstreamExecution, operationRoot, preAttemptSha, targetNodeId);
                downstreamExecution.setPreAttemptSha(null);
                downstreamExecution.setCheckpointRef(null);
                downstreamExecution.setPreAttemptCreatedAt(null);
                invalidatedExecutionIds.add(downstreamExecution.getId());
                invalidatedNodeIds.add(downstreamExecution.getNodeId());
            }
            nodeExecutionRepository.saveAll(downstreamExecutions);
        }
        appendRestoreAudit(run, targetExecution.getId(), targetNodeId, restoredRepositories);

        return new RevisitWorkspaceResult(
                preAttemptSha,
                checkpointRef,
                invalidatedExecutionIds,
                List.copyOf(invalidatedNodeIds)
        );
    }

    private PreparedRevisit prepareRollbackToExecution(
            RunEntity run,
            NodeExecutionEntity targetExecution,
            UUID sourceNodeExecutionId,
            String targetNodeId,
            boolean keepChanges
    ) {
        return prepareRollbackToExecution(run, targetExecution, sourceNodeExecutionId, targetNodeId, keepChanges, null);
    }

    private PreparedRevisit prepareRollbackToExecution(RunEntity run, NodeExecutionEntity targetExecution,
            UUID sourceNodeExecutionId, String targetNodeId, boolean keepChanges, RevisitCheckpoint frozen) {
        return prepareRollbackToExecution(run, targetExecution, sourceNodeExecutionId, targetNodeId, keepChanges, frozen, false);
    }

    private PreparedRevisit prepareRollbackToExecution(RunEntity run, NodeExecutionEntity targetExecution,
            UUID sourceNodeExecutionId, String targetNodeId, boolean keepChanges, RevisitCheckpoint frozen, boolean joinAuditTransaction) {
        if (keepChanges) {
            return new PreparedRevisit(null, null, List.of(), List.of());
        }
        String preAttemptSha = TextUtil.trimToNull(targetExecution.getPreAttemptSha());
        String checkpointRef = TextUtil.trimToNull(targetExecution.getCheckpointRef());
        if (preAttemptSha == null) {
            throw new ValidationException(
                    "PRE_ATTEMPT_SHA_NOT_FOUND: pre-attempt checkpoint is missing for node " + targetNodeId
            );
        }

        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("revisit-reset");

        List<java.util.Map<String, Object>> restoredRepositories = restoreRepositoriesFromCheckpoint(
                run, targetExecution, preAttemptSha, checkpointRef, operationRoot, targetNodeId, frozen);

        List<NodeExecutionEntity> downstreamExecutions = findDownstreamExecutions(
                run.getId(),
                targetExecution.getId(),
                sourceNodeExecutionId
        );
        Set<String> invalidatedNodeIds = new LinkedHashSet<>();
        List<UUID> invalidatedExecutionIds = new ArrayList<>();
        if (!downstreamExecutions.isEmpty()) {
            for (NodeExecutionEntity downstreamExecution : downstreamExecutions) {
                deleteDownstreamCheckpointRefs(run, downstreamExecution, operationRoot, preAttemptSha, targetNodeId);
                invalidatedExecutionIds.add(downstreamExecution.getId());
                invalidatedNodeIds.add(downstreamExecution.getNodeId());
            }
        }
        if (frozen == null) appendRestoreAudit(run, targetExecution.getId(), targetNodeId, restoredRepositories, joinAuditTransaction);

        return new PreparedRevisit(
                preAttemptSha,
                checkpointRef,
                invalidatedExecutionIds,
                List.copyOf(invalidatedNodeIds)
        );
    }

    private List<java.util.Map<String, Object>> restoreRepositoriesFromCheckpoint(
            RunEntity run,
            NodeExecutionEntity targetExecution,
            String primaryPreAttemptSha,
            String primaryCheckpointRef,
            Path operationRoot,
            String targetNodeId
    ) {
        return restoreRepositoriesFromCheckpoint(run, targetExecution, primaryPreAttemptSha, primaryCheckpointRef,
                operationRoot, targetNodeId, null);
    }

    private List<java.util.Map<String, Object>> restoreRepositoriesFromCheckpoint(RunEntity run,
            NodeExecutionEntity targetExecution, String primaryPreAttemptSha, String primaryCheckpointRef,
            Path operationRoot, String targetNodeId, RevisitCheckpoint frozen) {
        return restoreRepositoriesFromCheckpoint(run, targetExecution, primaryPreAttemptSha, primaryCheckpointRef,
                operationRoot, targetNodeId, frozen, LOCAL_REVISIT);
    }

    private List<java.util.Map<String, Object>> restoreRepositoriesFromCheckpoint(RunEntity run,
            NodeExecutionEntity targetExecution, String primaryPreAttemptSha, String primaryCheckpointRef,
            Path operationRoot, String targetNodeId, RevisitCheckpoint frozen, RevisitProgress progress) {
        List<java.util.Map<String, Object>> result = new ArrayList<>();
        List<RunRepositoryWorkspace> runRepositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        var switches = new HashMap<String, BranchSwitch>();
        // Check all branch sources before discarding changes in the first repository.
        for (var repository : runRepositories) {
            requireCurrentRevisit(progress.current());
            Path logs = operationRoot.resolve(repository.alias());
            ensureOperationRoot(logs);
            var branch = readBranch(run, repository.root(), logs);
            var change = planBranchSwitch(run, repository, branch, primaryPreAttemptSha, targetNodeId);
            if (change != null) switches.put(repository.alias(), change);
        }
        for (RunRepositoryWorkspace repository : runRepositories) {
            requireCurrentRevisit(progress.current());
            Path repositoryOperationRoot = operationRoot.resolve(repository.alias());

            String checkpointRef = checkpointRefFor(run, targetExecution, repository, primaryCheckpointRef);
            String restoreTarget = repository.alias().equals(runRepositories.getFirst().alias())
                    ? primaryPreAttemptSha
                    : checkpointRef;
            if (frozen != null) {
                var expected = frozen.repositories().stream().filter(item -> item.alias().equals(repository.alias())).findFirst()
                        .orElseThrow(() -> new ru.hgd.sdlc.domain.shared.ConflictException("Frozen repository checkpoint is missing"));
                if (!expected.projectRoot().equals(repository.root().toString())) throw new ru.hgd.sdlc.domain.shared.ConflictException("Revisit repository moved");
                restoreTarget = expected.commitSha();
            }
            requireCurrentRevisit(progress.current());
            cleanUntrackedProjectFiles(
                    run,
                    restoreTarget,
                    targetNodeId,
                    repository.root(),
                    repositoryOperationRoot,
                    "revisit_pre_restore_clean"
            );
            var branch = switches.get(repository.alias());
            if (branch != null) {
                switchWorkBranch(run, repository, branch, repositoryOperationRoot, restoreTarget, targetNodeId);
            }
            boolean restored = false;
            if (frozen != null) {
                var diff = runGitCommand(run, List.of("git", "diff", "--quiet", restoreTarget, "--", "."),
                        repository.root(), repositoryOperationRoot.resolve("reconcile.stdout.log"), repositoryOperationRoot.resolve("reconcile.stderr.log"));
                if (diff.exitCode() > 1) ensureCommandSuccess("reconcile checkpoint", restoreTarget, targetNodeId, diff);
                var indexDiff = runGitCommand(run, List.of("git", "diff", "--cached", "--quiet", restoreTarget, "--", "."),
                        repository.root(), repositoryOperationRoot.resolve("reconcile-index.stdout.log"), repositoryOperationRoot.resolve("reconcile-index.stderr.log"));
                if (indexDiff.exitCode() > 1) ensureCommandSuccess("reconcile checkpoint index", restoreTarget, targetNodeId, indexDiff);
                restored = diff.exitCode() == 0 && indexDiff.exitCode() == 0;
            }
            requireCurrentRevisit(progress.current());
            if (!restored) restoreWorkspaceFromCheckpoint(run, restoreTarget, repository.root(), repositoryOperationRoot, targetNodeId);
            else ensureStillOnWorkBranch(run, restoreTarget, repository.root(), repositoryOperationRoot, targetNodeId);
            cleanUntrackedProjectFiles(
                    run,
                    restoreTarget,
                    targetNodeId,
                    repository.root(),
                    repositoryOperationRoot,
                    "revisit_clean"
            );
            if (run.usesPerAttemptCheckpoints()) {
                verifyRestoredTree(run, restoreTarget, targetNodeId, repository.root(), repositoryOperationRoot);
            }
            if (branch != null && auditTxService != null) {
                auditTxService.appendAudit(run.getId(), targetExecution.getId(), null,
                        "revisit_work_branch_restored", ActorType.SYSTEM, "runtime",
                        jsonPayloads.mapOf("alias", repository.alias(), "expected", branch.expected(), "actual", branch.actual()));
            }
            if (run.usesPerAttemptCheckpoints()) {
                progress.restored().accept(repository.alias(), restoreTarget);
            }
            result.add(jsonPayloads.mapOf(
                    "alias", repository.alias(),
                    "pre_attempt_sha", restoreTarget,
                    "checkpoint_ref", checkpointRef,
                    "project_root", repository.root().toString()
            ));
        }
        return result;
    }

    private void requireCurrentRevisit(BooleanSupplier current) {
        if (!current.getAsBoolean()) {
            throw new ConflictException("Rework is no longer current");
        }
    }

    private String checkpointRefFor(RunEntity run, NodeExecutionEntity execution,
            RunRepositoryWorkspace repository, String primaryCheckpointRef) {
        var primary = runRepositoryWorkspaceService.repositoriesForRun(run).getFirst();
        return CheckpointRefs.forRevisit(run, execution, repository.alias(), repository.alias().equals(primary.alias()),
                primaryCheckpointRef);
    }

    private void deleteDownstreamCheckpointRefs(
            RunEntity run,
            NodeExecutionEntity downstreamExecution,
            Path operationRoot,
            String preAttemptSha,
            String targetNodeId
    ) {
        for (RunRepositoryWorkspace repository : runRepositoryWorkspaceService.repositoriesForRun(run)) {
            String downstreamRef = checkpointRefFor(
                    run,
                    downstreamExecution,
                    repository,
                    TextUtil.trimToNull(downstreamExecution.getCheckpointRef())
            );
            deleteHiddenCheckpointRefIfExists(
                    run,
                    downstreamRef,
                    repository.root(),
                    operationRoot.resolve(repository.alias()),
                    preAttemptSha,
                    targetNodeId
            );
        }
    }

    private void appendRestoreAudit(
            RunEntity run,
            UUID executionId,
            String targetNodeId,
            List<java.util.Map<String, Object>> repositories
    ) {
        appendRestoreAudit(run, executionId, targetNodeId, repositories, false);
    }

    private void appendRestoreAudit(RunEntity run, UUID executionId, String targetNodeId,
            List<java.util.Map<String, Object>> repositories, boolean joinTransaction) {
        if (auditTxService == null) return;
        Object payload = jsonPayloads.mapOf("target_node_id", targetNodeId, "repositories", repositories);
        if (joinTransaction) {
            auditTxService.appendAuditInCurrentTransaction(run.getId(), executionId, null,
                    "revisit_workspace_restored", ActorType.SYSTEM, "runtime", payload);
            return;
        }
        auditTxService.appendAudit(
                run.getId(),
                executionId,
                null,
                "revisit_workspace_restored",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "target_node_id", targetNodeId,
                        "repositories", repositories
                )
        );
    }

    private void ensureOperationRoot(Path operationRoot) {
        try {
            Files.createDirectories(operationRoot);
        } catch (IOException ex) {
            throw new NodeFailureException(
                    "REVISIT_WORKSPACE_RESET_FAILED",
                    "Failed to prepare revisit operation directory",
                    false
            );
        }
    }

    private void verifyRestoredTree(RunEntity run, String checkpointSha, String targetNodeId,
            Path workingDirectory, Path operationRoot) {
        for (List<String> command : List.of(
                List.of("git", "diff", "--quiet", checkpointSha, "--", "."),
                List.of("git", "diff", "--cached", "--quiet", checkpointSha, "--", "."))) {
            CommandResult result = runGitCommand(run, command, workingDirectory,
                    operationRoot.resolve("verify-tree.stdout.log"), operationRoot.resolve("verify-tree.stderr.log"));
            ensureCommandSuccess("verify restored checkpoint tree", checkpointSha, targetNodeId, result);
        }
    }

    private void restoreWorkspaceFromCheckpoint(
            RunEntity run,
            String checkpointSha,
            Path workingDirectory,
            Path operationRoot,
            String targetNodeId
    ) {
        String headBefore = null;
        if (run.usesPerAttemptCheckpoints()) {
            var head = runGitCommand(run, List.of("git", "rev-parse", "HEAD"), workingDirectory,
                    operationRoot.resolve("head-before.stdout.log"), operationRoot.resolve("head-before.stderr.log"));
            ensureCommandSuccess("resolve HEAD", checkpointSha, targetNodeId, head);
            headBefore = head.stdout().trim();
        }
        CommandResult restoreResult = runGitCommand(
                run,
                run.usesPerAttemptCheckpoints()
                        ? List.of("git", "restore", "--source=" + checkpointSha, "--staged", "--worktree", "--", ".")
                        : List.of("git", "checkout", checkpointSha, "--", "."),
                workingDirectory,
                operationRoot.resolve("revisit_restore.stdout.log"),
                operationRoot.resolve("revisit_restore.stderr.log")
        );
        ensureCommandSuccess("git checkout checkpoint", checkpointSha, targetNodeId, restoreResult);

        ensureStillOnWorkBranch(run, checkpointSha, workingDirectory, operationRoot, targetNodeId);
        if (headBefore != null) {
            var head = runGitCommand(run, List.of("git", "rev-parse", "HEAD"), workingDirectory,
                    operationRoot.resolve("head-after.stdout.log"), operationRoot.resolve("head-after.stderr.log"));
            ensureCommandSuccess("resolve HEAD", checkpointSha, targetNodeId, head);
            if (!headBefore.equals(head.stdout().trim())) {
                throw new ConflictException("Revisit restore changed HEAD");
            }
        }
    }

    private void cleanUntrackedProjectFiles(
            RunEntity run,
            String preAttemptSha,
            String targetNodeId,
            Path workingDirectory,
            Path operationRoot,
            String logPrefix
    ) {
        CommandResult cleanResult = runGitCommand(
                run,
                gitCleanCommand(run, workingDirectory),
                workingDirectory,
                operationRoot.resolve(logPrefix + ".stdout.log"),
                operationRoot.resolve(logPrefix + ".stderr.log")
        );
        ensureCommandSuccess("git clean -fd", preAttemptSha, targetNodeId, cleanResult);
    }

    private List<String> gitCleanCommand(RunEntity run, Path workingDirectory) {
        if (workingDirectory.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "clean", "-fd", "-e", ".hgsdlc/");
        }
        return List.of("git", "clean", "-fd");
    }

    private record BranchSwitch(String expected, String actual, String startPoint) {}

    private CommandResult readBranch(RunEntity run, Path root, Path logs) {
        return runGitCommand(run, List.of("git", "rev-parse", "--abbrev-ref", "HEAD"), root,
                logs.resolve("revisit_branch.stdout.log"), logs.resolve("revisit_branch.stderr.log"));
    }

    private BranchSwitch planBranchSwitch(RunEntity run, RunRepositoryWorkspace repository,
            CommandResult branch, String checkpointSha, String targetNodeId) {
        ensureCommandSuccess("read HEAD", checkpointSha, targetNodeId, branch);
        String expected = run.usesPerAttemptCheckpoints() ? repository.workBranch() : run.getWorkBranch();
        String actual = branch.stdout().trim();
        if (expected.equals(actual)) return null;

        String local = "refs/heads/" + expected;
        if (readCheckpointGit(() -> gitCommandRunner.readCheckpointCommit(repository.root(), local)).exitCode() == 0) {
            return new BranchSwitch(expected, actual, null);
        }
        String remote = "refs/remotes/origin/" + repository.targetBranch();
        var base = readCheckpointGit(() -> gitCommandRunner.readCheckpointCommit(repository.root(), remote));
        if (base.exitCode() != 0) {
            throw new NodeFailureException("REVISIT_WORKSPACE_RESET_FAILED",
                    "Work branch not found for " + repository.alias() + ": " + local + " or " + remote,
                    false, jsonPayloads.mapOf("alias", repository.alias(), "target_node_id", targetNodeId,
                            "pre_attempt_sha", checkpointSha, "expected_work_branch", expected,
                            "actual_work_branch", actual, "reason", "branch_not_found", "source_ref", remote));
        }
        return new BranchSwitch(expected, actual, base.stdout().trim());
    }

    private void switchWorkBranch(RunEntity run, RunRepositoryWorkspace repository, BranchSwitch branch,
            Path logs, String checkpointSha, String targetNodeId) {
        // Full rollback discards tracked edits. Avoid forcing checkout over untracked or ignored paths.
        var discard = runGitCommand(run, List.of("git", "restore", "--source=HEAD", "--staged", "--worktree", "--", "."),
                repository.root(), logs.resolve("discard.stdout.log"), logs.resolve("discard.stderr.log"));
        ensureCommandSuccess("discard tracked changes", checkpointSha, targetNodeId, discard);
        var command = new ArrayList<>(List.of("git", "switch", "--no-guess", "--no-overwrite-ignore"));
        if (branch.startPoint() == null) {
            command.add(branch.expected());
        } else {
            command.addAll(List.of("--no-track", "-c", branch.expected(), branch.startPoint()));
        }
        var result = runGitCommand(run, command, repository.root(),
                logs.resolve("switch.stdout.log"), logs.resolve("switch.stderr.log"));
        ensureCommandSuccess("switch " + repository.alias() + " from " + branch.actual() + " to " + branch.expected(),
                checkpointSha, targetNodeId, result);
        validateWorkBranch(checkpointSha, targetNodeId, branch.expected(),
                readBranch(run, repository.root(), logs));
    }

    private void ensureStillOnWorkBranch(
            RunEntity run,
            String checkpointSha,
            Path workingDirectory,
            Path operationRoot,
            String targetNodeId
    ) {
        CommandResult branchResult = readBranch(run, workingDirectory, operationRoot);
        String expectedBranch = run.getWorkBranch();
        if (run.usesPerAttemptCheckpoints()) {
            expectedBranch = runRepositoryWorkspaceService.repositoriesForRun(run).stream()
                    .filter(repository -> repository.root().equals(workingDirectory))
                    .map(RunRepositoryWorkspace::workBranch)
                    .findFirst()
                    .orElseThrow(() -> new ConflictException("Revisit repository is no longer selected"));
        }
        validateWorkBranch(checkpointSha, targetNodeId, expectedBranch, branchResult);
    }

    private void validateWorkBranch(String checkpointSha, String targetNodeId, String expectedBranch,
            CommandResult branchResult) {
        ensureCommandSuccess("git rev-parse --abbrev-ref HEAD", checkpointSha, targetNodeId, branchResult);
        String branchName = TextUtil.trimToNull(branchResult.stdout());
        if (!expectedBranch.equals(branchName)) {
            throw new NodeFailureException(
                    "REVISIT_WORKSPACE_RESET_FAILED",
                    "Rollback left work branch context: expected " + expectedBranch + ", actual " + branchName,
                    false,
                    jsonPayloads.mapOf(
                            "target_node_id", targetNodeId,
                            "pre_attempt_sha", checkpointSha,
                            "expected_work_branch", expectedBranch,
                            "actual_work_branch", branchName
                    )
            );
        }
    }

    private CommandResult readCheckpointGit(CheckpointGitRead read) {
        try {
            return read.execute();
        } catch (IOException ex) {
            throw new NodeFailureException("CHECKPOINT_INVALID", "Could not read the Git checkpoint: " + ex.getMessage(), false);
        }
    }

    @FunctionalInterface
    private interface CheckpointGitRead {
        CommandResult execute() throws IOException;
    }

    private List<NodeExecutionEntity> findDownstreamExecutions(
            UUID runId,
            UUID targetExecutionId,
            UUID sourceNodeExecutionId
    ) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        int targetIndex = indexOfExecution(executions, targetExecutionId);
        if (targetIndex < 0) {
            return List.of();
        }
        int sourceIndex = indexOfExecution(executions, sourceNodeExecutionId);
        int upperExclusive = sourceIndex >= 0 ? sourceIndex + 1 : executions.size();
        if (targetIndex + 1 >= upperExclusive) {
            return List.of();
        }
        return new ArrayList<>(executions.subList(targetIndex + 1, upperExclusive));
    }

    private int indexOfExecution(List<NodeExecutionEntity> executions, UUID executionId) {
        if (executionId == null) {
            return -1;
        }
        for (int i = 0; i < executions.size(); i++) {
            if (executionId.equals(executions.get(i).getId())) {
                return i;
            }
        }
        return -1;
    }

    private void deleteHiddenCheckpointRefIfExists(
            RunEntity run,
            String ref,
            Path workingDirectory,
            Path operationRoot,
            String preAttemptSha,
            String targetNodeId
    ) {
        CommandResult resolveResult = runGitCommand(
                run,
                List.of("git", "rev-parse", "--verify", ref + "^{commit}"),
                workingDirectory,
                operationRoot.resolve("revisit_ref_resolve.stdout.log"),
                operationRoot.resolve("revisit_ref_resolve.stderr.log")
        );
        if (resolveResult.exitCode() != 0) {
            return;
        }
        CommandResult deleteResult = runGitCommand(
                run,
                List.of("git", "update-ref", "-d", ref),
                workingDirectory,
                operationRoot.resolve("revisit_ref_delete.stdout.log"),
                operationRoot.resolve("revisit_ref_delete.stderr.log")
        );
        ensureCommandSuccess("git update-ref -d", preAttemptSha, targetNodeId, deleteResult);
    }

    private CommandResult runGitCommand(
            RunEntity run,
            List<String> command,
            Path workingDirectory,
            Path stdoutPath,
            Path stderrPath
    ) {
        try {
            return run.getStatus() == RunStatus.CANCELLED
                    ? gitCommandRunner.runGitCommandAfterCancellation(run.getId(), command, workingDirectory, stdoutPath, stderrPath)
                    : gitCommandRunner.runGitCommand(run.getId(), command, workingDirectory, stdoutPath, stderrPath);
        } catch (IOException ex) {
            throw new NodeFailureException(
                    "REVISIT_WORKSPACE_RESET_FAILED",
                    "Revisit workspace reset failed: " + ex.getMessage(),
                    false
            );
        }
    }

    private void ensureCommandSuccess(
            String operation,
            String preAttemptSha,
            String targetNodeId,
            CommandResult result
    ) {
        if (result.exitCode() == 0) {
            return;
        }
        String detail = TextUtil.truncate(TextUtil.trimToNull(result.stderr()), 500);
        if (detail == null) {
            detail = TextUtil.truncate(TextUtil.trimToNull(result.stdout()), 500);
        }
        throw new NodeFailureException(
                "REVISIT_WORKSPACE_RESET_FAILED",
                operation + " failed for pre-attempt sha " + preAttemptSha
                        + (detail == null ? "" : ": " + detail),
                false,
                jsonPayloads.mapOf(
                        "target_node_id", targetNodeId,
                        "pre_attempt_sha", preAttemptSha,
                        "stdout", TextUtil.truncate(result.stdout(), 4000),
                        "stderr", TextUtil.truncate(result.stderr(), 4000)
                )
        );
    }

    public record RevisitProgress(BooleanSupplier current, BiConsumer<String, String> restored) {}

    public record RevisitWorkspaceResult(
            String preAttemptSha,
            String checkpointRef,
            List<UUID> invalidatedExecutionIds,
            List<String> invalidatedNodeIds,
            RevisitSelection selection
    ) {
        public RevisitWorkspaceResult(String preAttemptSha, String checkpointRef,
                List<UUID> invalidatedExecutionIds, List<String> invalidatedNodeIds) {
            this(preAttemptSha, checkpointRef, invalidatedExecutionIds, invalidatedNodeIds, null);
        }
    }

    public record PreparedRevisit(
            String preAttemptSha,
            String checkpointRef,
            List<UUID> invalidatedExecutionIds,
            List<String> invalidatedNodeIds,
            RevisitSelection selection
    ) {
        public PreparedRevisit(String preAttemptSha, String checkpointRef,
                List<UUID> invalidatedExecutionIds, List<String> invalidatedNodeIds) {
            this(preAttemptSha, checkpointRef, invalidatedExecutionIds, invalidatedNodeIds, null);
        }
    }

    public record RevisitSelection(UUID targetExecutionId, long targetVersion, List<UUID> excludedExecutionIds,
            List<RepositoryCheckpoint> repositories) {
        public RevisitSelection {
            excludedExecutionIds = List.copyOf(excludedExecutionIds);
            repositories = List.copyOf(repositories);
        }

        public RevisitSelection(UUID targetExecutionId, long targetVersion, List<UUID> excludedExecutionIds) {
            this(targetExecutionId, targetVersion, excludedExecutionIds, List.of());
        }
    }
}
