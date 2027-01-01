package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.port.in.GateReadUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatBacklinkReader;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.application.execution.result.GateWithChatResult;
import ru.hgd.sdlc.application.execution.result.InputGatePermissionsResult;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateReviewCycleStatus;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;
import ru.hgd.sdlc.domain.execution.GateReviewSlotStatus;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static ru.hgd.sdlc.application.execution.service.RunReadQueryService.OPEN_GATE_STATUSES;

@Service
@RequiredArgsConstructor
public class GateReadQueries implements GateReadUseCase {
    private final RunAccess authorizationService;
    private final RunReadQueryService runReads;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final GateReviewCycleRepository gateReviewCycleRepository;
    private final GateReviewSlotRepository gateReviewSlotRepository;
    private final GateReviewPolicyService reviewPolicy;
    private final AiClarificationAccessPolicy clarifications;
    private final GateChatBacklinkReader chatBacklinks;

    @Override
    public Optional<GateInstanceEntity> findCurrentGate(UUID runId) {
        return runReads.findCurrentGate(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<GateInstanceEntity> findGateInbox(User user) {
        if (user != null && !user.isEnabled()) return List.of();
        List<GateInstanceEntity> all = authorizationService.listAccessibleOpenGates(user, OPEN_GATE_STATUSES);
        if (user == null) {
            return all;
        }
        return all.stream()
                .filter(gate -> switch (gate.getGateKind()) {
                    case HUMAN_APPROVAL -> approvalInboxTask(gate, user);
                    case HUMAN_INPUT -> inputInboxTask(gate, user);
                    case AI_CLARIFICATION -> clarifications.isInboxTask(gate, user);
                })
                .toList();
    }

    private boolean inputInboxTask(GateInstanceEntity gate, User user) {
        try {
            return reviewPolicy.inputPermissions(gate, user).permissions().canSubmit();
        } catch (ForbiddenException | NotFoundException | ConflictException | ValidationException ex) {
            return false;
        }
    }

    private boolean approvalInboxTask(GateInstanceEntity gate, User user) {
        try {
            RunEntity run = reviewPolicy.requireReadAccess(gate.getRunId(), user);
            if (gate.getStatus() == GateStatus.REVIEW_IN_PROGRESS) {
                return gateReviewCycleRepository.findByGateId(gate.getId())
                        .filter(cycle -> cycle.getStatus() == GateReviewCycleStatus.IN_PROGRESS)
                        .map(cycle -> gateReviewSlotRepository.findByCycleId(cycle.getId()).stream()
                                .filter(slot -> slot.getStatus() == GateReviewSlotStatus.PENDING
                                        || slot.getStatus() == GateReviewSlotStatus.IN_PROGRESS)
                                .anyMatch(slot -> reviewerInboxTask(gate, run, slot, user)))
                        .orElse(false);
            }
            reviewPolicy.requireTakeoverAction(gate, run, user);
            return true;
        } catch (ForbiddenException | NotFoundException | ConflictException | ValidationException ex) {
            return false;
        }
    }

    private boolean reviewerInboxTask(GateInstanceEntity gate, RunEntity run, GateReviewSlotEntity slot, User user) {
        try {
            reviewPolicy.requireReviewerAction(gate, run, slot, user);
            return true;
        } catch (ForbiddenException | ConflictException ex) {
            return false;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public InputGatePermissionsResult findInputGatePermissions(UUID gateId, User user) {
        var gate = gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        return reviewPolicy.inputPermissions(gate, user);
    }

    @Override
    @Transactional(readOnly = true)
    public List<GateWithChatResult> findGatesWithChatByRunId(UUID runId, User user) {
        List<GateInstanceEntity> gates = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId);
        Map<UUID, GateChatInfoView> chatByGateId = chatBacklinks.findChatInfoByGateIds(
                gates.stream().map(GateInstanceEntity::getId).toList(), user.getId());
        return gates.stream()
                .map(gate -> {
                    GateChatInfoView chat = chatByGateId.get(gate.getId());
                    return new GateWithChatResult(
                            gate,
                            chat == null ? null : chat.conversationId(),
                            chat == null ? null : chat.title());
                })
                .toList();
    }
}
