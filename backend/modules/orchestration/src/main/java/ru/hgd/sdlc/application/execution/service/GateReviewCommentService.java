package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewReplyCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentContext;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import ru.hgd.sdlc.domain.auth.TeamRole;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

@Service
public class GateReviewCommentService {
    private final ExecutionGateInstanceRepository gates;
    private final GateReviewCycleRepository cycles;
    private final GateReviewSlotRepository slots;
    private final GateReviewCommentRepository comments;
    private final GateReviewPolicyService policy;
    private final GateReviewRequestReceiptService receipts;
    private final Optional<GateReviewCommentContext> localContext;
    private final GateReviewCommentContextSnapshot contexts;
    private OwnedGateAdmission ownedAdmission;
    private RunWorkerQueueRepository ownerQueue;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnerQueue(RunWorkerQueueRepository ownerQueue) {
        this.ownerQueue = ownerQueue;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnedAdmission(OwnedGateAdmission ownedAdmission) {
        this.ownedAdmission = ownedAdmission;
    }

    public boolean requiresConfirmedContext() {
        return ownedAdmission != null;
    }

    public GateReviewCommentService(ExecutionGateInstanceRepository gates, GateReviewCycleRepository cycles,
            GateReviewSlotRepository slots, GateReviewCommentRepository comments, GateReviewPolicyService policy,
            GateReviewRequestReceiptService receipts, Optional<GateReviewCommentContext> localContext,
            GateReviewCommentContextSnapshot contexts) {
        this.gates = gates;
        this.cycles = cycles;
        this.slots = slots;
        this.comments = comments;
        this.policy = policy;
        this.receipts = receipts;
        this.localContext = localContext;
        this.contexts = contexts;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String confirmContext(UUID gateId, CreateGateReviewCommentCommand selection, User actor) {
        var gate = getGate(gateId);
        var run = requireContextAccess(gate, actor);
        validateVisualCommand(gate, selection);
        return requireLocalContext().confirmContext(gate, run, selection, actor,
                (currentRun, currentGate) -> policy.requireDiscussionAction(currentGate, currentRun,
                        discussionSlots(gateId), actor));
    }

    private GateReviewCommentContext requireLocalContext() {
        return localContext.orElseThrow(() -> new RunWorkerUnavailableException("Worker workspace is unavailable"));
    }

    @Transactional(readOnly = true)
    public UUID requireContextRun(UUID gateId, User actor) {
        return requireContextAccess(getGate(gateId), actor).getId();
    }

    private RunEntity requireContextAccess(GateInstanceEntity gate, User actor) {
        var run = policy.requireMutationAccess(gate.getRunId(), actor);
        policy.requireDiscussionAction(gate, run, discussionSlots(gate.getId()), actor);
        return run;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateReviewCommentEntity create(UUID gateId, CreateGateReviewCommentCommand command, User actor) {
        return create(gateId, command, actor, () -> confirmContext(gateId, command, actor));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateReviewCommentEntity create(UUID gateId, CreateGateReviewCommentCommand command, User actor,
            Supplier<String> refreshProof) {
        GateInstanceEntity gate = getGate(gateId);
        policy.requireMutationAccess(gate.getRunId(), actor);
        if (command == null || command.clientRequestId() == null || actor.getId() == null) {
            throw new ValidationException("UUID client_request_id and actor id are required");
        }
        // Current run access precedes replay; discussion eligibility and phase apply only to new writes.
        if (command.visualContext() != null) {
            if (ownedAdmission == null || ownerQueue == null) {
                throw new RunWorkerUnavailableException("Worker workspace is unavailable");
            }
            return ownedAdmission.acceptPreparedDiscussionMessage(gateId, "comment", command.clientRequestId(), actor,
                    command.receiptPayload(), GateReviewCommentEntity.class,
                    () -> policy.requireMutationAccess(gate.getRunId(), actor),
                    () -> refreshVisualProof(gateId, command, actor, refreshProof), owner -> {
                        if (!ownerQueue.lockForTransition(owner, RunStatus.WAITING_GATE)) {
                            throw new ConflictException("The Run owner or active gate changed during visual confirmation");
                        }
                    }, locked -> createGuarded(locked.gate(), locked.run(), command, actor));
        }
        if (ownedAdmission != null) {
            return ownedAdmission.acceptDiscussionMessage(gateId, "comment", command.clientRequestId(), actor,
                    command.receiptPayload(), GateReviewCommentEntity.class,
                    () -> policy.requireMutationAccess(gate.getRunId(), actor),
                    locked -> createGuarded(locked.gate(), locked.run(), command, actor));
        }
        return receipts.executeInTransaction(gateId, "comment", actor.getId(), command.clientRequestId(),
                command.receiptPayload(), GateReviewCommentEntity.class, () -> {
                    var current = lockShared(gateId);
                    return createGuarded(current, policy.requireMutationAccess(current.getRunId(), actor), command, actor);
                });
    }

    /** An external line selection has no UI proof. Prepare it after replay and outside the write transaction. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateReviewCommentEntity createConfirmed(UUID gateId, CreateGateReviewCommentCommand command, User actor,
            Function<CreateGateReviewCommentCommand, String> confirm) {
        if (command == null || actor.getId() == null || command.clientRequestId() == null
                || command.visualContext() != null || command.contextSignature() != null
                || command.body() == null || command.body().isBlank()) {
            throw new ValidationException("A fresh review comment and request ID are required");
        }
        if (ownedAdmission == null) {
            throw new RunWorkerUnavailableException("Worker workspace is unavailable");
        }
        return ownedAdmission.acceptPreparedDiscussionMessage(gateId, "comment", command.clientRequestId(), actor,
                command.receiptPayload(), GateReviewCommentEntity.class,
                () -> requireCommentAccess(getGate(gateId), command, actor, false),
                () -> prepareComment(gateId, command, actor, confirm), prepared -> {},
                (locked, prepared) -> {
                    requireCommentAccess(locked.gate(), prepared, actor, true);
                    return createGuarded(locked.gate(), locked.run(), prepared, actor);
                });
    }

    private CreateGateReviewCommentCommand prepareComment(UUID gateId, CreateGateReviewCommentCommand command, User actor,
            Function<CreateGateReviewCommentCommand, String> confirm) {
        var gate = getGate(gateId);
        requireContextAccess(gate, actor);
        if (!contexts.hasSelection(command)) return command;
        if (command.range() == null || command.selectedText() == null || command.selectedText().isEmpty()) {
            throw new ValidationException("A complete text selection is required");
        }
        if (command.selectedText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 8192) {
            throw new ValidationException("selected_text must not exceed 8192 UTF-8 bytes");
        }
        String proof;
        try {
            // The context binding covers the actor, file and quote. Keep the comment body on the control plane.
            proof = confirm.apply(withContext(command, null, null));
        } catch (ValidationException stale) {
            // The request shape was checked by the HTTP adapter. The owner's HEAD or selected text no longer matches.
            throw new ConflictException("The selected review context has changed");
        }
        return withContext(command, command.body(), proof);
    }

    private static CreateGateReviewCommentCommand withContext(CreateGateReviewCommentCommand command,
                                                               String body, String proof) {
        return new CreateGateReviewCommentCommand(command.expectedSlotVersion(), command.reviewerRole(),
                command.repositoryAlias(), command.filePath(), command.diffSide(), command.baseSha(), command.headSha(),
                command.range(), command.selectedText(), body, command.clientRequestId(), command.artifactContext(), proof);
    }

    void requireCurrentDiscussionAccess(GateInstanceEntity gate, TeamRole requested, User actor) {
        var run = policy.requireMutationAccess(gate.getRunId(), actor);
        policy.requireDiscussionRead(gate, run, actor);
        if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) {
            policy.requireDiscussionAccess(gate, run, discussionSlots(gate.getId()), actor);
            if (requested != null) reviewerSlot(gate, requested, actor);
        } else if (requested != null) {
            throw new ForbiddenException("Reviewer role unavailable on this gate");
        }
    }

    private void requireCommentAccess(GateInstanceEntity gate, CreateGateReviewCommentCommand command, User actor,
                                      boolean newWrite) {
        requireCurrentDiscussionAccess(gate, command.reviewerRole(), actor);
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            if (command.reviewerRole() != null || command.expectedSlotVersion() != null) {
                throw new ValidationException("Reviewer slots require a human approval gate");
            }
            return;
        }
        if (command.reviewerRole() == null && command.expectedSlotVersion() == null) {
            policy.requireAssigneeAccess(gate, actor);
            return;
        }
        var reviewer = reviewerSlot(gate, command.reviewerRole(), actor);
        if (!newWrite) return;
        var slot = slots.findByIdForUpdate(reviewer.getId())
                .orElseThrow(() -> new ConflictException("Reviewer slot disappeared"));
        policy.requireReviewerAction(gate, policy.requireMutationAccess(gate.getRunId(), actor), slot, actor);
        if (command.expectedSlotVersion() == null) throw new ValidationException("expected_slot_version is required");
        if (command.expectedSlotVersion() != slot.getResourceVersion()
                || slot.getStatus() != GateReviewSlotStatus.PENDING && slot.getStatus() != GateReviewSlotStatus.IN_PROGRESS) {
            throw new ConflictException("Reviewer slot changed or is final");
        }
    }

    // Repeatable receipts require current identity and project membership, independently of cycle phase.
    GateReviewSlotEntity reviewerSlot(GateInstanceEntity gate, TeamRole requested, User actor) {
        policy.requireMutationAccess(gate.getRunId(), actor);
        var eligible = discussionSlots(gate.getId()).stream()
                .filter(slot -> requested == null || requested == slot.getReviewerRole())
                .filter(slot -> {
                    try {
                        policy.requireReviewerAccess(gate.getRunId(), slot.getReviewerRole(), slot.getReviewerUserId(), actor);
                        return true;
                    } catch (ForbiddenException denied) {
                        return false;
                    }
                }).toList();
        if (eligible.isEmpty()) throw new ForbiddenException("The requested reviewer slot is unavailable to this actor");
        if (eligible.size() != 1) throw new ValidationException("Choose a reviewer_role");
        return eligible.getFirst();
    }

    private RunWork refreshVisualProof(UUID gateId, CreateGateReviewCommentCommand command, User actor,
            Supplier<String> refreshProof) {
        var gate = getGate(gateId);
        requireContextAccess(gate, actor);
        validateVisualCommand(gate, command);
        if (command.body() == null || command.body().isBlank()) throw new ValidationException("Nonempty body is required");
        var proof = contexts.requireConfirmedSelection(gate, actor.getId(), command);
        if (!command.contextSignature().equals(refreshProof.get())) {
            throw new ConflictException("The selected visual context has changed");
        }
        return proof.owner();
    }

    private void validateVisualCommand(GateInstanceEntity gate, CreateGateReviewCommentCommand command) {
        if (command == null || command.visualContext() == null) return;
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL || command.range() != null || command.selectedText() != null) {
            throw new ValidationException("Visual context requires a Human Approval gate and cannot include a line selection");
        }
    }

    @Transactional(readOnly = true)
    public List<GateReviewCommentEntity> list(UUID gateId, User actor) {
        var gate = getGate(gateId);
        policy.requireDiscussionRead(gate, policy.requireReadAccess(gate.getRunId(), actor), actor);
        return comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void delete(UUID gateId, UUID messageId, User actor) {
        var gate = getGate(gateId);
        policy.requireMutationAccess(gate.getRunId(), actor);
        // A message has only one possible delete operation per author. Its id also identifies a retry.
        if (ownedAdmission != null) {
            ownedAdmission.acceptDiscussionMessage(gateId, "delete_comment", messageId, actor, messageId,
                    Boolean.class, () -> policy.requireMutationAccess(gate.getRunId(), actor),
                    locked -> deleteGuarded(locked.gate(), locked.run(), messageId, actor));
            return;
        }
        receipts.executeInTransaction(gateId, "delete_comment", actor.getId(), messageId, messageId,
                Boolean.class, () -> {
                    var current = gates.findByIdForUpdate(gateId).orElseThrow(() -> new NotFoundException("Gate not found"));
                    return deleteGuarded(current, policy.requireMutationAccess(current.getRunId(), actor), messageId, actor);
                });
    }

    private boolean deleteGuarded(GateInstanceEntity current, RunEntity run, UUID messageId, User actor) {
        UUID gateId = current.getId();
        var root = comments.findById(messageId).filter(message -> gateId.equals(message.getGateId())).orElse(null);
        if (root != null) {
            requireAuthor(root.getAuthorUserId(), actor);
            if (root.getDeletedAt() != null) return true;
            policy.requireDiscussionAction(current, run, discussionSlots(gateId), actor);
            if (comments.hasActiveReplies(root.getId())) {
                throw new ConflictException("A comment with replies cannot be deleted");
            }
            root.setDeletedAt(Instant.now());
            comments.save(root);
            return true;
        }
        var reply = comments.findReplyById(messageId).filter(message -> gateId.equals(message.getGateId()))
                .orElseThrow(() -> new NotFoundException("Discussion message not found"));
        requireAuthor(reply.getAuthorUserId(), actor);
        if (reply.getDeletedAt() != null) return true;
        policy.requireDiscussionAction(current, run, discussionSlots(gateId), actor);
        reply.setDeletedAt(Instant.now());
        comments.saveReply(reply);
        return true;
    }

    private void requireAuthor(UUID authorId, User actor) {
        if (!authorId.equals(actor.getId())) throw new ForbiddenException("Only the author can delete a discussion message");
    }

    private GateReviewCommentEntity createGuarded(GateInstanceEntity gate, RunEntity run,
            CreateGateReviewCommentCommand command, User actor) {
        UUID gateId = gate.getId();
        policy.requireDiscussionAction(gate, run, discussionSlots(gateId), actor);
        if (command.body() == null || command.body().isBlank()) throw new ValidationException("Nonempty body is required");
        validateVisualCommand(gate, command);
        var proof = command.visualContext() == null ? null : contexts.requireConfirmedSelection(gate, actor.getId(), command);
        var visual = proof == null ? null : proof.visualContext();
        var artifact = proof != null ? proof.artifact() : requiresConfirmedContext() ? contexts.requireConfirmed(gate, actor.getId(), command)
                : requireLocalContext().validateContext(command, gate, run, actor);
        var cycle = cycles.findByGateId(gateId).orElse(null);
        var range = command.range();
        return comments.save(GateReviewCommentEntity.builder().id(UUID.randomUUID()).gateId(gateId)
                .reviewCycleId(cycle == null ? null : cycle.getId()).authorUserId(actor.getId())
                .authorUsername(actor.getUsername()).authorRole(actor.getGlobalRole() == null
                        ? actor.getTeamRole().name() : actor.getGlobalRole().name())
                .contextType(visual != null ? "VISUAL" : artifact == null ? command.repositoryAlias() == null ? "GENERAL" : "CODE" : "RUN_ARTIFACT")
                .artifactPath(artifact == null ? null : artifact.workspacePath())
                .artifactContentSha256(artifact == null ? null : artifact.contentSha256())
                .producerNodeId(artifact == null ? null : artifact.producerNodeId())
                .producerNodeExecutionId(artifact == null ? null : artifact.producerNodeExecutionId())
                .producerAttemptNo(artifact == null ? null : artifact.producerAttemptNo())
                .repositoryAlias(command.repositoryAlias()).filePath(command.filePath()).diffSide(command.diffSide())
                .baseSha(command.baseSha()).headSha(command.headSha())
                .startLine(range == null ? null : range.startLine()).startColumn(range == null ? null : range.startColumn())
                .endLine(range == null ? null : range.endLine()).endColumn(range == null ? null : range.endColumn()).selectedText(command.selectedText())
                .body(visual != null && visual.operation() != null ? visual.operation().instruction() : command.body())
                .visualContextJson(visual == null ? null : contexts.serializeVisual(visual))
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
        var request = new ReplyReceipt(rootId, command);
        if (ownedAdmission != null) {
            return ownedAdmission.acceptDiscussionMessage(gateId, "reply", command.clientRequestId(), actor, request,
                    GateReviewReplyEntity.class, () -> policy.requireMutationAccess(gate.getRunId(), actor),
                    locked -> replyGuarded(locked.gate(), locked.run(), rootId, command, actor));
        }
        return receipts.executeInTransaction(gateId, "reply", actor.getId(), command.clientRequestId(),
                request, GateReviewReplyEntity.class, () -> {
                    var current = lockShared(gateId);
                    return replyGuarded(current, policy.requireMutationAccess(current.getRunId(), actor), rootId, command, actor);
                });
    }

    private GateReviewReplyEntity replyGuarded(GateInstanceEntity gate, RunEntity run, UUID rootId,
            CreateGateReviewReplyCommand command, User actor) {
        UUID gateId = gate.getId();
        policy.requireDiscussionAction(gate, run, discussionSlots(gateId), actor);
        if (requireRoot(gateId, rootId).getDeletedAt() != null) {
            throw new ConflictException("The root comment has been deleted");
        }
        if (command.body() == null || command.body().isBlank()) throw new ValidationException("Nonempty body is required");
        return comments.saveReply(GateReviewReplyEntity.builder().id(UUID.randomUUID()).gateId(gateId)
                .rootCommentId(rootId).authorUserId(actor.getId()).authorUsername(actor.getUsername())
                .authorRole(actor.getGlobalRole() == null ? actor.getTeamRole().name() : actor.getGlobalRole().name())
                .body(command.body()).createdAt(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS))
                .clientRequestId(command.clientRequestId()).build());
    }

    private GateInstanceEntity lockShared(UUID gateId) {
        return gates.findByIdForShare(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    private record ReplyReceipt(UUID rootCommentId, CreateGateReviewReplyCommand command) {}

    private GateReviewCommentEntity requireRoot(UUID gateId, UUID rootId) {
        return comments.findById(rootId).filter(root -> gateId.equals(root.getGateId()))
                .orElseThrow(() -> new NotFoundException("Root comment not found"));
    }

    private List<GateReviewSlotEntity> discussionSlots(UUID gateId) {
        return cycles.findByGateId(gateId).map(cycle -> slots.findByCycleId(cycle.getId())).orElse(List.of());
    }

    private GateInstanceEntity getGate(UUID id) {
        return gates.findById(id).orElseThrow(() -> new NotFoundException("Gate not found: " + id));
    }
}
