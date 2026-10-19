package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewReplyCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class GateReviewCommentService {
    private final HumanApprovalContract approvalContract;
    private final ExecutionGateInstanceRepository gates;
    private final GateReviewCycleRepository cycles;
    private final GateReviewSlotRepository slots;
    private final GateReviewCommentRepository comments;
    private final GateReviewPolicyService policy;
    private final GateReviewRequestReceiptService receipts;
    private final RunRepositoryWorkspaceService workspaces;
    private final RunBranchSyncService git;

    public GateReviewCommentService(ExecutionGateInstanceRepository gates, GateReviewCycleRepository cycles,
            GateReviewSlotRepository slots, GateReviewCommentRepository comments, GateReviewPolicyService policy,
            GateReviewRequestReceiptService receipts, RunRepositoryWorkspaceService workspaces, RunBranchSyncService git, HumanApprovalContract approvalContract) {
        this.approvalContract = approvalContract;
        this.gates = gates;
        this.cycles = cycles;
        this.slots = slots;
        this.comments = comments;
        this.policy = policy;
        this.receipts = receipts;
        this.workspaces = workspaces;
        this.git = git;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateReviewCommentEntity create(UUID gateId, CreateGateReviewCommentCommand command, User actor) {
        GateInstanceEntity gate = getGate(gateId);
        policy.requireMutationAccess(gate.getRunId(), actor);
        if (command == null || command.clientRequestId() == null || actor.getId() == null) {
            throw new ValidationException("UUID client_request_id and actor id are required");
        }
        // Current run access precedes replay; discussion eligibility and phase apply only to new writes.
        return receipts.executeInTransaction(gateId, "comment", actor.getId(), command.clientRequestId(),
                command, GateReviewCommentEntity.class, () -> createGuarded(gateId, command, actor));
    }

    @Transactional(readOnly = true)
    public List<GateReviewCommentEntity> list(UUID gateId, User actor) {
        var gate = getGate(gateId);
        policy.requireReadAccess(gate.getRunId(), actor);
        approvalContract.requireGate(gate);
        return comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId);
    }

    private GateReviewCommentEntity createGuarded(UUID gateId, CreateGateReviewCommentCommand command, User actor) {
        var gate = gates.findByIdForShare(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        var run = policy.requireMutationAccess(gate.getRunId(), actor);
        policy.requireDiscussionAction(gate, run, discussionSlots(gateId), actor);
        validateContext(command, run);
        var cycle = cycles.findByGateId(gateId).orElse(null);
        var range = command.range();
        return comments.save(GateReviewCommentEntity.builder().id(UUID.randomUUID()).gateId(gateId)
                .reviewCycleId(cycle == null ? null : cycle.getId()).authorUserId(actor.getId())
                .authorUsername(actor.getUsername()).authorRole(actor.getGlobalRole() == null
                        ? actor.getTeamRole().name() : actor.getGlobalRole().name())
                .repositoryAlias(command.repositoryAlias()).filePath(command.filePath()).diffSide(command.diffSide())
                .baseSha(command.baseSha()).headSha(command.headSha())
                .startLine(range == null ? null : range.startLine()).startColumn(range == null ? null : range.startColumn())
                .endLine(range == null ? null : range.endLine()).endColumn(range == null ? null : range.endColumn()).selectedText(command.selectedText()).body(command.body())
                .createdAt(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS))
                .clientRequestId(command.clientRequestId()).build());
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateReviewReplyEntity reply(UUID gateId, UUID rootId, CreateGateReviewReplyCommand command, User actor) {
        var gate = getGate(gateId);
        policy.requireMutationAccess(gate.getRunId(), actor);
        requireRoot(gateId, rootId);
        if (command == null || command.clientRequestId() == null || actor.getId() == null) {
            throw new ValidationException("UUID client_request_id and actor id are required");
        }
        // Root id is part of the receipt payload, so a key cannot be replayed into another thread.
        return receipts.executeInTransaction(gateId, "reply", actor.getId(), command.clientRequestId(),
                new ReplyReceipt(rootId, command), GateReviewReplyEntity.class, () -> {
                    var current = gates.findByIdForShare(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
                    var currentRun = policy.requireMutationAccess(current.getRunId(), actor);
                    policy.requireDiscussionAction(current, currentRun, discussionSlots(gateId), actor);
                    requireRoot(gateId, rootId);
                    if (command.body() == null || command.body().isBlank()) throw new ValidationException("Nonempty body is required");
                    return comments.saveReply(GateReviewReplyEntity.builder().id(UUID.randomUUID()).gateId(gateId)
                            .rootCommentId(rootId).authorUserId(actor.getId()).authorUsername(actor.getUsername())
                            .authorRole(actor.getGlobalRole() == null ? actor.getTeamRole().name() : actor.getGlobalRole().name())
                            .body(command.body()).createdAt(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS))
                            .clientRequestId(command.clientRequestId()).build());
                });
    }

    private record ReplyReceipt(UUID rootCommentId, CreateGateReviewReplyCommand command) {}

    private void requireRoot(UUID gateId, UUID rootId) {
        comments.findById(rootId).filter(root -> gateId.equals(root.getGateId()))
                .orElseThrow(() -> new NotFoundException("Root comment not found"));
    }

    private List<GateReviewSlotEntity> discussionSlots(UUID gateId) {
        return cycles.findByGateId(gateId).map(cycle -> slots.findByCycleId(cycle.getId())).orElse(List.of());
    }

    private void validateContext(CreateGateReviewCommentCommand command, RunEntity run) {
        if (command.body() == null || command.body().isBlank()) throw new ValidationException("Nonempty body is required");
        if (command.repositoryAlias() == null && command.filePath() == null && command.diffSide() == null
                && command.baseSha() == null && command.headSha() == null && command.range() == null
                && command.selectedText() == null) return;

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
    }

    private boolean positive(Integer value) { return value != null && value > 0; }
    private boolean fullSha(String value) { return value != null && value.matches("(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})"); }
    private GateInstanceEntity getGate(UUID id) {
        return gates.findById(id).orElseThrow(() -> new NotFoundException("Gate not found: " + id));
    }
}
