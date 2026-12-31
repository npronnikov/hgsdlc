package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.execution.command.FrozenDiscussion;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.GateCommandStateWriter;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.OwnedGateApprovalCommand;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand.FileRef;
import ru.hgd.sdlc.application.execution.command.OwnedGateReworkCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.SubmitGateReviewDecisionCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.port.in.GateCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository.AcceptedFile;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.result.GateReviewStateResult;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateInputArtifactValidation;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.ReworkCheckpointReader;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Accepts decisions against the stored Gate snapshot without contacting the owner or its workspace. */
@RequiredArgsConstructor
public class OwnedGateAdmission implements GateCommandUseCase {

    private final OperationGateway gateway;
    private final GateArtifactSelection gateArtifacts;
    private final RunWakeUseCase wakeup;
    private final GateReviewOutcomeTxService reviewOutcomes;
    private final IdempotencyService idempotency;
    private final RunAccess authorization;
    private final ExecutionRunRepository runs;
    private final ExecutionRunScheduleRepository schedules;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionNodeExecutionRepository executions;
    private final OwnedGateInputRepository inputs;
    private final GateDecisionPolicyService gatePolicy;
    private final GateReviewPolicyService reviewPolicy;
    private final GateCommitIdentityResolver commitIdentity;
    private final GateReviewCommentRepository reviewComments;
    private final GateReworkInstructionService reworkInstructions;
    private final ReworkCheckpointReader reworkCheckpoints;
    private final GateCommandStateWriter runState;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;

    @Override
    public GateKind requireDecisionAccess(UUID gateId, User user) {
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) {
            reviewPolicy.requireMutationAccess(gate.getRunId(), user);
        } else {
            authorization.requireGateRespond(gateId, user);
        }
        return gate.getGateKind();
    }

    @Override
    public OperationGateway.Response<AcceptedGateReply> acceptInput(UUID gateId, SubmitInputCommand command, String key,
            User user) {
        String scope = "human_input:" + gateId + ":" + user.getId();
        var request = gateRequest(requestKey(key), scope, gateId, "submission", command, AcceptedGateReply.class);
        return acceptInput(gateId, command, request, user);
    }

    @Override
    public OperationGateway.Response<AcceptedGateReply> acceptInput(UUID gateId, SubmitInputCommand command,
            OperationGateway.Request<AcceptedGateReply> request, User user) {
        gatePolicy.validateSubmitInputCommand(command);
        return gateway.acceptPreparedAndWake(request, () -> requireCurrentInputAccess(gateId, user),
                () -> command.artifacts().stream().map(this::decodeArtifact).toList(),
                () -> lockGate(gateId), (locked, artifacts) -> acceptLocked(locked, command, artifacts, user));
    }

    @Override
    public OperationGateway.Response<AcceptedGateReply> acceptApproval(UUID gateId, ApproveGateCommand command,
            String key, User user) {
        gatePolicy.validateApproveCommand(command);
        String scope = "gate_approve:" + gateId + ":" + user.getId();
        var request = gateRequest(requestKey(key), scope, gateId, "approval", command, AcceptedGateReply.class);
        return gateway.acceptAndWake(request, () -> requireCurrentAssignee(gateId, user),
                () -> lockGate(gateId), locked -> acceptApprovalLocked(locked, command, user, ActorType.HUMAN));
    }

    @Override
    public OperationGateway.Response<AcceptedGateReply> acceptExternalApproval(UUID gateId, ApproveGateCommand command,
            OperationGateway.Request<AcceptedGateReply> request, User user) {
        gatePolicy.validateApproveCommand(command);
        return gateway.acceptAndWake(request, () -> requireCurrentAssignee(gateId, user),
                () -> lockGate(gateId), locked -> {
                    verifySelection(locked, command.expectedGateVersion(), command.reviewedArtifactVersionIds());
                    return acceptApprovalLocked(locked, command, user, ActorType.HUMAN);
                });
    }

    /** The caller supplies its current access check and locks its resource before the Run and Gate. */
    public OperationGateway.Response<AcceptedGateReply> acceptSystemApproval(UUID gateId, UUID expectedRunId,
            ApproveGateCommand command, User user, OperationGateway.Request<AcceptedGateReply> request,
            Runnable requireAccess, Runnable lockPrerequisite) {
        return gateway.acceptAndWake(request, requireAccess, () -> {
            lockPrerequisite.run();
            return lockGate(gateId);
        }, locked -> {
            if (!expectedRunId.equals(locked.run().getId()) || locked.gate().getClosedAt() != null) {
                throw new ConflictException("The Gate is closed or belongs to a different Run");
            }
            return acceptApprovalLocked(locked, command, user, ActorType.SYSTEM);
        });
    }

    @Override
    public OperationGateway.Response<AcceptedGateReply> acceptRework(UUID gateId, GateKind kind, ReworkGateCommand command,
            String key, User user) {
        gatePolicy.validateReworkCommand(command);
        if (kind != GateKind.HUMAN_APPROVAL && kind != GateKind.HUMAN_INPUT) {
            throw new ValidationException("Gate does not support rework");
        }
        String scope = "gate_rework:" + gateId + ":" + user.getId();
        var request = gateRequest(requestKey(key), scope, gateId, "rework", command, AcceptedGateReply.class);
        return gateway.acceptAndWake(request, () -> requireReworkAccess(gateId, kind, user),
                () -> lockGate(gateId), locked -> acceptReworkLocked(locked, command, user));
    }

    @Override
    public OperationGateway.Response<AcceptedGateReply> acceptExternalRework(UUID gateId, GateKind kind, ReworkGateCommand command,
            OperationGateway.Request<AcceptedGateReply> request, User user) {
        gatePolicy.validateReworkCommand(command);
        if (kind != GateKind.HUMAN_APPROVAL && kind != GateKind.HUMAN_INPUT) {
            throw new ValidationException("Gate does not support rework");
        }
        return gateway.acceptAndWake(request, () -> requireReworkAccess(gateId, kind, user),
                () -> lockGate(gateId), locked -> {
                    verifySelection(locked, command.expectedGateVersion(), command.reviewedArtifactVersionIds());
                    return acceptReworkLocked(locked, command, user);
                });
    }

    private void requireReworkAccess(UUID gateId, GateKind kind, User user) {
        if (kind == GateKind.HUMAN_INPUT) requireCurrentInputAccess(gateId, user);
        else requireCurrentAssignee(gateId, user);
    }

    /** Only for new external decisions, after receipt lookup and under the Run and Gate locks. */
    private void verifySelection(LockedGate locked, long version, List<UUID> supplied) {
        var gate = locked.gate();
        if (gate.getResourceVersion() != version || gate.getClosedAt() != null || locked.run().getQueuedGateId() != null) {
            throw new ArtifactDownload.Failure(ArtifactDownload.Reason.GATE_VERSION_CONFLICT);
        }
        if (supplied == null) return;
        var ids = gateArtifacts.visible(gate.getRunId(), gate.getId(), version).stream()
                .map(ArtifactDownload.VisibleArtifact::artifactVersionId).collect(Collectors.toSet());
        if (!ids.equals(Set.copyOf(supplied))) {
            throw new ArtifactDownload.Failure(ArtifactDownload.Reason.ARTIFACT_VERSION_MISMATCH);
        }
    }

    <T> T acceptDiscussionMessage(UUID gateId, String operation, UUID requestId, User user, Object command,
            Class<T> responseType, Runnable requireAccess, Function<LockedGate, T> save) {
        String scope = "owned_gate_" + operation + ":" + gateId + ":" + user.getId();
        var request = gateRequest(requestId.toString(), scope, gateId, "message", command, responseType);
        return gateway.command(request, requireAccess, () -> lockGate(gateId),
                locked -> new OperationGateway.Response<>(200, save.apply(locked))).body();
    }

    <P, T> T acceptPreparedDiscussionMessage(UUID gateId, String operation, UUID requestId, User user,
            Object command, Class<T> responseType, Runnable requireAccess, java.util.function.Supplier<P> prepare,
            java.util.function.Consumer<P> lockPrerequisite, Function<LockedGate, T> save) {
        return acceptPreparedDiscussionMessage(gateId, operation, requestId, user, command, responseType,
                requireAccess, prepare, lockPrerequisite, (locked, prepared) -> save.apply(locked));
    }

    <P, T> T acceptPreparedDiscussionMessage(UUID gateId, String operation, UUID requestId, User user,
            Object command, Class<T> responseType, Runnable requireAccess, java.util.function.Supplier<P> prepare,
            java.util.function.Consumer<P> lockPrerequisite, BiFunction<LockedGate, P, T> save) {
        String scope = "owned_gate_" + operation + ":" + gateId + ":" + user.getId();
        var request = gateRequest(requestId.toString(), scope, gateId, "message", command, responseType);
        return gateway.commandPrepared(request, requireAccess, prepare, prepared -> {
            lockPrerequisite.accept(prepared);
            return lockGate(gateId);
        }, (locked, prepared) -> new OperationGateway.Response<>(200, save.apply(locked, prepared))).body();
    }

    OperationGateway.Response<ReviewVoteSnapshot> acceptReviewVote(UUID gateId, SubmitGateReviewDecisionCommand command,
            User voter, Runnable requireAccess, Function<LockedGate, OperationGateway.Response<ReviewVoteSnapshot>> vote) {
        String scope = "owned_gate_vote:" + gateId + ":" + voter.getId();
        var request = gateRequest(command.clientRequestId().toString(), scope, gateId, "vote", command,
                ReviewVoteSnapshot.class);
        return gateway.command(request, requireAccess, () -> lockGate(gateId), locked -> {
            var result = vote.apply(locked);
            if (result.body().accepted() != null) {
                wakeup.wakeAfterCommit(locked.run().getId());
            }
            return result;
        });
    }

    AcceptedGateReply queueReviewOutcome(LockedGate locked, UUID cycleId, User voter) {
        var outcome = reviewOutcomes.prepareInTransaction(locked.gate().getId(), cycleId);
        if (outcome.verdict() == GateReviewVerdict.APPROVE) {
            var command = jsonPayloads.parse(outcome.initialDecisionPayloadJson(), ApproveGateCommand.class);
            return queueApproval(locked, command, voter, ActorType.HUMAN, lockGateAttempt(locked), outcome)
                    .response().body();
        }
        var initial = jsonPayloads.parse(outcome.initialDecisionPayloadJson(), JsonNode.class);
        if (!(initial instanceof ObjectNode payload)) {
            throw new ConflictException("The review rework is missing its initial decision");
        }
        var savedDiscussion = payload.remove(FrozenDiscussion.FIELD);
        var command = jsonPayloads.parse(jsonPayloads.toJson(payload), ReworkGateCommand.class);
        var discussion = savedDiscussion == null || savedDiscussion.isNull()
                ? reworkInstructions.freezeApproval(locked.gate(), command, outcome.execution(),
                        reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(locked.gate().getId()))
                : jsonPayloads.parse(jsonPayloads.toJson(savedDiscussion), FrozenDiscussion.class);
        return queueRework(locked, command, voter, lockGateAttempt(locked), discussion, outcome).response().body();
    }

    private OperationGateway.Acceptance<AcceptedGateReply> acceptReworkLocked(LockedGate locked,
            ReworkGateCommand request, User user) {
        var run = locked.run();
        var gate = locked.gate();
        boolean input = gate.getGateKind() == GateKind.HUMAN_INPUT;
        if (input) requireInputAction(locked, user);
        else {
            reviewPolicy.requireHumanWriteAccess(run, user);
            reviewPolicy.requireAssigneeAction(gate, run, user);
        }
        gatePolicy.validateReworkGateState(gate, request.expectedGateVersion());
        var attempt = lockGateAttempt(locked);
        var comments = reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId());
        gatePolicy.requireKeepChangesForFileComments(request, comments);
        var actor = GateDecisionExecution.human(user.getUsername());
        var discussion = input
                ? new FrozenDiscussion(reworkInstructions.build(gate, request, actor, comments), comments, List.of())
                : reworkInstructions.freezeApproval(gate, request, actor, comments);
        return queueRework(locked, request, user, attempt, discussion, null);
    }

    private OperationGateway.Acceptance<AcceptedGateReply> queueRework(LockedGate locked, ReworkGateCommand request,
            User user, NodeExecutionEntity attempt, FrozenDiscussion discussion,
            GateReviewOutcomeTxService.Outcome review) {
        var run = locked.run();
        var gate = locked.gate();
        var flow = gatePolicy.parseFlowSnapshot(run);
        var node = gatePolicy.requireNode(flow, gate.getNodeId());
        String target = node.getHandlerTransition(TransitionName.ON_REWORK);
        gatePolicy.validateTransition(run, target, TransitionName.ON_REWORK);
        var plannedRequest = review == null ? request : gatePolicy.keepChangesForFileComments(request,
                reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()));
        var plan = gatePolicy.resolveReworkPlan(run, flow, target, plannedRequest);
        var checkpoint = reworkCheckpoints.freeze(run, target);
        var effective = new ReworkGateCommand(request.expectedGateVersion(), request.comment(), discussion.instruction(),
                plan.keepChanges(), plan.sessionPolicyEffective().apiValue(), request.reviewedArtifactVersionIds(), true,
                request.expectedDiscussionVersion());
        JsonNode snapshot = jsonPayloads.parse(gate.getPayloadJson(), JsonNode.class);
        if (!(snapshot instanceof ObjectNode payload)) {
            throw new ConflictException("The Gate snapshot is missing");
        }
        var commands = commandHistory(payload);
        var commandId = UUID.randomUUID();
        var acceptedAt = Instant.now();
        var command = new OwnedGateReworkCommand(1, commandId, review == null ? "REWORK" : "REVIEW_OUTCOME", "ACCEPTED",
                run.getId(), gate.getId(), attempt.getId(), run.getResourceVersion(), gate.getResourceVersion(),
                attempt.getResourceVersion(), user.getId(), user.getUsername(), acceptedAt, target,
                request.expectedDiscussionVersion(), request, effective, discussion,
                checkpoint.checkpoint(), checkpoint.targetAgentSessionId(), checkpoint.runSessionId(),
                review == null ? null : review.verdict(), review == null ? null : review.execution());
        if (!inputs.markPendingGate(run.getId(), gate.getId())) {
            throw new ConflictException("A Gate command is already pending for the Run");
        }
        commands.add(objectMapper.valueToTree(command));
        return queue(locked, payload, commandId, command.expectedGateVersion(), acceptedAt, user, ActorType.HUMAN,
                review == null ? OwnedGateReworkCommand.REWORK_ACCEPTED : "gate_review_outcome_accepted",
                Map.of("command_id", commandId), TransitionName.ON_REWORK);
    }

    private void requireCurrentAssignee(UUID gateId, User user) {
        var gate = gates.findById(gateId).filter(row -> row.getGateKind() == GateKind.HUMAN_APPROVAL)
                .orElseThrow(() -> new NotFoundException("Approval Gate not found"));
        reviewPolicy.requireMutationAccess(gate.getRunId(), user);
        reviewPolicy.requireAssigneeAccess(gate, user);
    }

    private OperationGateway.Acceptance<AcceptedGateReply> acceptApprovalLocked(LockedGate locked,
            ApproveGateCommand command, User user, ActorType actorType) {
        var run = locked.run();
        var gate = locked.gate();
        reviewPolicy.requireHumanWriteAccess(run, user);
        reviewPolicy.requireAssigneeAction(gate, run, user);
        gatePolicy.validateApproveGateState(gate, command.expectedGateVersion());
        return queueApproval(locked, command, user, actorType, lockGateAttempt(locked), null);
    }

    private OperationGateway.Acceptance<AcceptedGateReply> queueApproval(LockedGate locked, ApproveGateCommand command,
            User user, ActorType actorType, NodeExecutionEntity attempt, GateReviewOutcomeTxService.Outcome review) {
        var run = locked.run();
        var gate = locked.gate();
        var node = gatePolicy.requireNode(gatePolicy.parseFlowSnapshot(run), gate.getNodeId());
        String target = node.getHandlerTransition(TransitionName.ON_APPROVE);
        gatePolicy.validateTransition(run, target, TransitionName.ON_APPROVE);

        JsonNode snapshot = jsonPayloads.parse(gate.getPayloadJson(), JsonNode.class);
        if (!(snapshot instanceof ObjectNode payload) || !payload.path("review_base_head_shas").isObject()) {
            throw new ConflictException("The Gate has no frozen review base");
        }
        var frozenHeads = payload.get(OwnedGateApprovalCommand.REVIEW_HEAD_SHAS);
        var heads = readReviewShas(frozenHeads == null ? payload.path("review_base_head_shas") : frozenHeads);
        var trees = readReviewShas(payload.path(OwnedGateApprovalCommand.REVIEW_TREE_SHAS));
        if (heads.isEmpty() || !heads.keySet().equals(trees.keySet())) {
            throw new ConflictException("The Gate has no confirmed review contents");
        }
        var commands = commandHistory(payload);
        var commandId = UUID.randomUUID();
        var acceptedAt = Instant.now();
        String approver = review == null ? user.getUsername() : review.execution().initiatedByUsername();
        var approval = new OwnedGateApprovalCommand(1, commandId, review == null ? "APPROVE" : "REVIEW_OUTCOME", "ACCEPTED",
                run.getId(), gate.getId(), attempt.getId(), run.getResourceVersion(), gate.getResourceVersion(),
                attempt.getResourceVersion(), user.getId(), user.getUsername(), acceptedAt, target, command,
                commitIdentity.resolve(run.getProjectId(), actorType == ActorType.SYSTEM ? null : approver), heads, trees,
                review == null ? null : review.verdict(), review == null ? null : review.execution());
        if (!inputs.markPendingGate(run.getId(), gate.getId())) {
            throw new ConflictException("A Gate command is already pending for the Run");
        }

        commands.add(objectMapper.valueToTree(approval));
        return queue(locked, payload, commandId, approval.expectedGateVersion(), acceptedAt, user, actorType,
                review == null ? "gate_approval_accepted" : "gate_review_outcome_accepted",
                Map.of("command_id", commandId), TransitionName.ON_APPROVE);
    }

    private Map<String, String> readReviewShas(JsonNode snapshot) {
        Map<String, String> shas = new LinkedHashMap<>();
        for (var entry : snapshot.properties()) {
            if (!entry.getValue().isTextual() || !entry.getValue().textValue().matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
                throw new ConflictException("The Gate review snapshot contains an invalid Git object ID");
            }
            shas.put(entry.getKey(), entry.getValue().textValue());
        }
        return shas;
    }

    private NodeExecutionEntity lockGateAttempt(LockedGate locked) {
        var run = locked.run();
        var gate = locked.gate();
        if (run.getClearedAt() != null || run.getQueuedGateId() != null
                || !inputs.lockAttempt(run.getId(), gate.getNodeExecutionId())) {
            throw new ConflictException("The Gate attempt is no longer available");
        }
        var attempt = executions.findByIdAndRunId(gate.getNodeExecutionId(), run.getId())
                .orElseThrow(() -> new ConflictException("The Gate attempt is no longer available"));
        gatePolicy.requireCurrentExecution(run, gate, attempt);
        if (gate.getGateKind() == GateKind.HUMAN_INPUT && !NodeKind.HUMAN_INPUT.equals(attempt.getNodeKind())) {
            throw new ConflictException("The Gate attempt is no longer waiting for input");
        }
        return attempt;
    }

    LockedGate lockGate(UUID gateId) {
        UUID runId = gates.findRunIdByGateId(gateId).orElseThrow(() -> new NotFoundException("Gate not found"));
        RunEntity run = RunStatusChangeLock.lock(runs, schedules, runId);
        var gate = gates.findByIdForUpdate(gateId).filter(current -> runId.equals(current.getRunId()))
                .orElseThrow(() -> new NotFoundException("Gate not found"));
        return new LockedGate(run, gate);
    }

    private void requireCurrentInputAccess(UUID gateId, User user) {
        var gate = authorization.requireGateRespond(gateId, user);
        if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
            var run = runs.findById(gate.getRunId()).orElseThrow(() -> new NotFoundException("Run not found"));
            var node = gatePolicy.requireNode(gatePolicy.parseFlowSnapshot(run), gate.getNodeId());
            gatePolicy.enforceGateRole(node, user);
        }
    }

    private void requireInputAction(LockedGate locked, User user) {
        var node = gatePolicy.requireNode(gatePolicy.parseFlowSnapshot(locked.run()), locked.gate().getNodeId());
        reviewPolicy.requireInputAction(locked.gate(), locked.run(), node, user);
    }

    private OperationGateway.Acceptance<AcceptedGateReply> acceptLocked(LockedGate locked,
            SubmitInputCommand command, List<SubmittedBytes> artifacts, User user) {
        var run = locked.run();
        var gate = locked.gate();
        gatePolicy.validateSubmitInputGateState(gate, command.expectedGateVersion());
        requireInputAction(locked, user);
        var attempt = lockGateAttempt(locked);
        JsonNode snapshot = jsonPayloads.parse(gate.getPayloadJson(), JsonNode.class);
        if (!(snapshot instanceof ObjectNode payload) || !payload.path("human_input_artifacts").isArray()) {
            throw new ConflictException("The Gate has no frozen input file snapshot");
        }
        var commands = commandHistory(payload);
        var commandId = UUID.randomUUID();
        var acceptedAt = Instant.now();
        var bound = bindFiles(payload.path("human_input_artifacts"), artifacts);
        var accepted = new OwnedGateInputCommand(1, commandId, "HUMAN_INPUT", "ACCEPTED", run.getId(),
                gate.getId(), attempt.getId(), run.getResourceVersion(), gate.getResourceVersion(),
                attempt.getResourceVersion(), user.getId(), acceptedAt, TextUtil.trimToNull(command.comment()),
                commandId, bound.stream().map(BoundFile::ref).toList());
        if (!inputs.stage(run.getId(), gate.getId(), commandId, bound.stream().map(BoundFile::bytes).toList())) {
            throw new ConflictException("A Gate command is already pending for the Run");
        }

        commands.add(objectMapper.valueToTree(accepted));
        return queue(locked, payload, commandId, accepted.expectedGateVersion(), acceptedAt, user, ActorType.HUMAN,
                "gate_input_accepted", Map.of("command_id", commandId, "file_count", bound.size()), TransitionName.ON_SUBMIT);
    }

    private OperationGateway.Acceptance<AcceptedGateReply> queue(LockedGate locked, ObjectNode payload, UUID commandId,
            long gateVersion, Instant acceptedAt, User user, ActorType actorType, String event,
            Map<String, Object> details, String transition) {
        var run = locked.run();
        var gate = locked.gate();
        gate.setPayloadJson(jsonPayloads.toJson(payload));
        gates.save(gate);
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedAt(acceptedAt);
        run.setQueuedReason(event);
        String actorId = actorType == ActorType.SYSTEM ? user.getUsername() : user.getId().toString();
        runState.save(run, gate, event, actorType, actorId, details);
        var reply = new AcceptedGateReply(gate.getId(), run.getId(), commandId,
                gate.getStatus().name().toLowerCase(Locale.ROOT), gateVersion + 1, "queued", transition);
        return new OperationGateway.Acceptance<>(run.getId(), new OperationGateway.Response<>(202, reply));
    }

    private ArrayNode commandHistory(ObjectNode payload) {
        if (!payload.has("worker_commands")) {
            return payload.putArray("worker_commands");
        }
        if (!(payload.get("worker_commands") instanceof ArrayNode commands)) {
            throw new ConflictException("The Gate command history is invalid");
        }
        for (var command : commands) {
            if ("ACCEPTED".equals(command.path("status").asText())) {
                throw new ConflictException("A command is already pending for this Gate");
            }
        }
        return commands;
    }

    private List<BoundFile> bindFiles(JsonNode allowed, List<SubmittedBytes> submitted) {
        var result = new ArrayList<BoundFile>();
        var paths = new HashSet<String>();
        for (var artifact : submitted) {
            var match = matchArtifact(allowed, artifact.request());
            String workspacePath = match.path("workspace_path").asText();
            Path relative = Path.of(workspacePath);
            if (relative.isAbsolute() || !relative.normalize().equals(relative)
                    || !"run".equals(match.path("scope").asText()) || !relative.startsWith(".hgsdlc/nodes")
                    || relative.getNameCount() <= 1 || !paths.add(workspacePath)) {
                throw new ConflictException("The Gate has an invalid or repeated input file path");
            }
            if (!match.has("expected_previous_sha")) {
                throw new ConflictException("The Gate input file has no frozen previous checksum");
            }
            int fileNo = result.size();
            var ref = new FileRef(fileNo, match.path("artifact_key").asText(), match.path("scope").asText(),
                    match.path("path").asText(), workspacePath,
                    match.path("expected_previous_sha").asText(null), ChecksumUtil.sha256(artifact.bytes()));
            result.add(new BoundFile(ref, new AcceptedFile(fileNo, relative.getFileName().toString(), artifact.bytes())));
        }
        return result;
    }

    private JsonNode matchArtifact(JsonNode allowed, SubmittedArtifact requested) {
        for (JsonNode artifact : allowed) {
            if (requested.artifactKey().trim().equals(artifact.path("artifact_key").asText())
                    && requested.path().trim().equals(artifact.path("path").asText())
                    && "run".equalsIgnoreCase(requested.scope().trim()) && "run".equals(artifact.path("scope").asText())) {
                return artifact;
            }
        }
        throw new ValidationException("Submitted artifact is not allowed for this human_input Gate");
    }

    private SubmittedBytes decodeArtifact(SubmittedArtifact artifact) {
        GateInputArtifactValidation.validateSubmittedArtifact(artifact);
        return new SubmittedBytes(artifact, GateInputArtifactValidation.decodeBase64(artifact.contentBase64()));
    }

    private <T> OperationGateway.Request<T> gateRequest(String key, String scope, UUID gateId,
            String commandField, Object command, Class<T> responseType) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("gate_id", gateId);
        payload.put(commandField, command);
        // Earlier API JVMs serialized the two Map.of entries in either order.
        return new OperationGateway.Request<>(key, scope, idempotency.hashPayload(payload), responseType,
                idempotency.hashPayload(payload.reversed()));
    }

    private String requestKey(String value) {
        try {
            if (value != null) {
                String canonical = UUID.fromString(value).toString();
                if (canonical.equalsIgnoreCase(value)) {
                    return canonical;
                }
            }
        } catch (IllegalArgumentException ignored) {
        }
        throw new ValidationException("Idempotency-Key must be a UUID");
    }

    record ReviewVoteSnapshot(ReviewState review, AcceptedGateReply accepted) {
        // Earlier V2 receipts stored the same state together with presentation labels.
        @JsonIgnoreProperties(ignoreUnknown = true)
        record ReviewState(GateReviewStateResult state) {}
    }

    record LockedGate(RunEntity run, GateInstanceEntity gate) {}
    private record SubmittedBytes(SubmittedArtifact request, byte[] bytes) {}
    private record BoundFile(FileRef ref, AcceptedFile bytes) {}
}
