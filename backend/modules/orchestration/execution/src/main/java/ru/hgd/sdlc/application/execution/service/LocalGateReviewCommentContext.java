package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.VisualHtmlAnchor;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.RunStatus;
import java.util.Objects;
import java.util.Optional;
import java.util.Locale;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentContext;
import ru.hgd.sdlc.application.execution.result.RunArtifactContext;
import ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot;
import ru.hgd.sdlc.application.execution.support.RunArtifactSourceReader;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.UUID;
import java.util.function.BiConsumer;

@Service
@RequiredArgsConstructor
public class LocalGateReviewCommentContext implements GateReviewCommentContext {
    private final RunRepositoryWorkspaceService workspaces;
    private final RunBranchSyncService git;
    private final GitReviewService sources;
    private final GateTxService gateTransactions;
    private final GateReviewCommentContextSnapshot contexts;
    private final Optional<WorkerRegistrationSession> registration;
    private final RunWorkerQueueRepository ownerQueue;
    private final RunWorkflowLockService workflowLocks;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @Override
    public String confirmContext(GateInstanceEntity gate, RunEntity run, CreateGateReviewCommentCommand selection,
            User actor, BiConsumer<RunEntity, GateInstanceEntity> requireAccess) {
        UUID gateId = gate.getId();
        if (selection != null && selection.visualContext() != null && actor.getId() != null) {
            return workflowLocks.withLock(run.getId(), () -> confirmVisualContext(gate, run, selection, actor, requireAccess));
        }
        if (selection == null || selection.selectedText() == null || selection.range() == null
                || actor.getId() == null) {
            throw new ValidationException("A file selection and actor identity are required");
        }
        var artifact = validateContext(selection, gate, run, actor);
        String contentSha;
        if (artifact != null) {
            contentSha = artifact.contentSha256();
        } else {
            var diff = sources.buildGateDiff(gateId, selection.repositoryAlias() + "/" + selection.filePath(), null, actor);
            String content = "BASE".equals(selection.diffSide()) ? diff.originalContent() : diff.modifiedContent();
            if (diff.binary() || diff.tooLarge() || content == null
                    || !selection.repositoryAlias().equals(diff.repositoryAlias())
                    || !selection.filePath().equals(diff.filePath())
                    || !selection.baseSha().equals(diff.baseSha()) || !selection.headSha().equals(diff.headSha())) {
                throw new ConflictException("The selected file is no longer at the displayed diff");
            }
            RunArtifactSourceReader.requireSelection(content, selection.range(), selection.selectedText());
            contentSha = ChecksumUtil.sha256(content);
        }
        var proof = contexts.confirm(gateId, actor.getId(), selection, contentSha, artifact);
        String signature = contexts.signature(proof);
        gateTransactions.confirmCommentContext(run.getId(), gateId, signature, proof,
                requireAccess);
        return signature;
    }

    private String confirmVisualContext(GateInstanceEntity gate, RunEntity run,
            CreateGateReviewCommentCommand command, User actor, BiConsumer<RunEntity, GateInstanceEntity> requireAccess) {
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL || !run.getId().equals(gate.getRunId())) {
            throw new ValidationException("Visual context requires a Human Approval gate");
        }
        if (command.range() != null || command.selectedText() != null) {
            throw new ValidationException("Visual anchor and line selection cannot be combined");
        }
        var owner = registration.filter(WorkerRegistrationSession::canAccessOwnedWorkspace)
                .orElseThrow(() -> new RunWorkerUnavailableException("Worker workspace is unavailable"));
        var work = ownerQueue.findOwnedRun(owner.identity(), run.getId())
                .filter(owned -> owned.status() == RunStatus.WAITING_GATE)
                .map(RunWorkerQueueRepository.OwnedRun::fence)
                .orElseThrow(() -> new RunWorkerUnavailableException("The active visual review owner is unavailable"));
        if (!run.getId().equals(work.runId()) || work.attemptId() == null
                || !work.attemptId().equals(gate.getNodeExecutionId()) || !Objects.equals(work.nodeId(), gate.getNodeId())) {
            throw new ConflictException("The active visual review gate has changed");
        }
        var artifact = command.artifactContext() == null ? null : new RunArtifactContext(command.artifactContext().workspacePath(),
                command.artifactContext().contentSha256(), null, null, null);
        var source = sources.readVisualSource(gate, run, new GitReviewService.VisualSourceRequest(command.repositoryAlias(),
                command.filePath(), command.diffSide(), command.baseSha(), command.headSha(), artifact), actor);
        String path = artifact == null ? command.filePath() : artifact.workspacePath();
        var confirmed = path.toLowerCase(Locale.ROOT).endsWith(".svg")
                ? VisualHtmlAnchor.confirmSvg(source.bytes(), command.visualContext())
                : VisualHtmlAnchor.confirm(source.bytes(), command.visualContext());
        var proof = contexts.confirmVisual(gate.getId(), actor.getId(), command, source.artifact(), confirmed, work);
        String signature = contexts.signature(proof);
        if (!owner.canAccessOwnedWorkspace()) throw new RunWorkerUnavailableException("Worker workspace is unavailable");
        gateTransactions.confirmOwnedVisualCommentContext(work, gate.getId(), signature, proof, requireAccess);
        return signature;
    }

    @Override
    public RunArtifactContext validateContext(
            CreateGateReviewCommentCommand command, GateInstanceEntity gate, RunEntity run, User actor) {
        if (command.artifactContext() != null) {
            if (command.repositoryAlias() != null || command.filePath() != null || command.diffSide() != null
                    || command.baseSha() != null || command.headSha() != null) throw new ValidationException("Mixed Git and artifact context");
            var context = command.artifactContext();
            String path = context.workspacePath();
            if (path == null || path.length() > 2048 || !path.startsWith(".hgsdlc/") || !path.equals(path.trim())
                    || path.contains("\\") || path.contains(":") || path.indexOf('\0') >= 0
                    || java.util.Arrays.stream(path.split("/", -1)).anyMatch(segment -> segment.isEmpty() || segment.equals(".") || segment.equals(".."))
                    || context.contentSha256() == null || !context.contentSha256().matches("[0-9a-f]{64}")) {
                throw new ValidationException("Invalid artifact path or content_sha256");
            }
            var source = sources.buildGateDiff(gate.getId(), path, null, actor);
            var saved = source.artifactContext();
            if (saved == null) throw new ValidationException("Artifact Source is not commentable");
            if (!saved.contentSha256().equals(context.contentSha256())) {
                throw new ru.hgd.sdlc.domain.shared.ConflictException("STALE_ARTIFACT_SOURCE: Source changed; refresh and select current text");
            }
            RunArtifactSourceReader.requireSelection(source.modifiedContent(), command.range(), command.selectedText());
            return saved;
        }
        if (command.repositoryAlias() == null && command.filePath() == null && command.diffSide() == null
                && command.baseSha() == null && command.headSha() == null && command.range() == null
                && command.selectedText() == null) return null;

        String alias = command.repositoryAlias();
        String path = command.filePath();
        if (alias == null || alias.isBlank() || alias.length() > 255
                || path == null || path.isBlank() || path.length() > 2048 || !path.equals(path.trim())
                || path.startsWith("/") || path.contains("\\") || path.contains(":" ) || path.indexOf('\0') >= 0) {
            throw new ValidationException("Repository alias and repository-relative file_path are required");
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) throw new ValidationException("Invalid repository-relative file_path");
        }
        if (!"BASE".equals(command.diffSide()) && !"HEAD".equals(command.diffSide())) throw new ValidationException("diff_side must be BASE or HEAD");
        var range = command.range();
        if (range == null || !positive(range.startLine()) || !positive(range.startColumn())
                || !positive(range.endLine()) || !positive(range.endColumn()) || range.endLine() < range.startLine()
                || (range.endLine().equals(range.startLine()) && range.endColumn() <= range.startColumn())) {
            throw new ValidationException("Invalid selection range");
        }
        if (command.selectedText() == null || command.selectedText().isEmpty()) {
            throw new ValidationException("selected_text is required");
        }
        if (!fullSha(command.baseSha()) || !fullSha(command.headSha())) throw new ValidationException("base_sha and head_sha must be full commit SHA");
        var repository = workspaces.repositoriesForRun(run).stream().filter(repo -> repo.alias().equals(alias)).findFirst()
                .orElseThrow(() -> new ValidationException("repository_alias does not belong to this run"));
        if (!git.isCommitObjectId(run, repository, command.baseSha()) || !git.isCommitObjectId(run, repository, command.headSha())) {
            throw new ValidationException("base_sha and head_sha must be actual commits in the selected repository");
        }
        // Do not compare against current file text: HEAD selections may be uncommitted and the modal can outlive a file change.
        return null;
    }

    private boolean positive(Integer value) { return value != null && value > 0; }
    private boolean fullSha(String value) { return value != null && value.matches("(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})"); }
}
