package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.TakeoverCompletionMode;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
public class TakeoverReplyRecovery {
    static final String SESSION_ID = "takeover_session_id";
    static final String COMPLETION_REQUEST_ID = "takeover_completion_request_id";

    private final AuthorizationService authorization;
    private final JsonPayloads json;

    public TakeoverReplyRecovery(AuthorizationService authorization, JsonPayloads json) {
        this.authorization = authorization;
        this.json = json;
    }

    Optional<TakeoverResult> recover(GateInstanceEntity before, Long expectedGateVersion, UUID requestId, User user,
            TakeoverCompletionMode completionMode) {
        if (expectedGateVersion == null || before.getResourceVersion() != expectedGateVersion) {
            return Optional.empty();
        }
        var observed = authorization.requireGateRespond(before.getId(), user);
        if (!before.getRunId().equals(observed.getRunId()) || observed.getResourceVersion() - 1 != expectedGateVersion) {
            return Optional.empty();
        }
        var receipt = payload(observed.getPayloadJson());
        var runStatus = provenStatus(before, observed, receipt, requestId.toString(), user.getUsername(), completionMode);
        if (runStatus == null) {
            return Optional.empty();
        }
        var currentRun = authorization.requireRunView(before.getRunId(), user);
        if (currentRun.getStatus().isStoppingOrCancelled()
                || (runStatus != RunStatus.QUEUED && currentRun.getStatus() != runStatus)) {
            return Optional.empty();
        }
        return Optional.of(new TakeoverResult(observed.getId(), observed.getStatus(), observed.getResourceVersion(), runStatus));
    }

    private RunStatus provenStatus(GateInstanceEntity before, GateInstanceEntity observed, Map<String, Object> receipt,
            String requestId, String caller, TakeoverCompletionMode completionMode) {
        if (completionMode == null) {
            return HumanApprovalContract.isAssigneePhase(before.getStatus())
                    && observed.getStatus() == GateStatus.TAKEOVER_IN_PROGRESS
                    && requestId.equals(receipt.get(SESSION_ID)) && caller.equals(receipt.get("takeover_started_by"))
                    && before.getStatus().name().equals(originPhase(receipt)) ? RunStatus.HUMAN_TAKEOVER : null;
        }
        var previous = payload(before.getPayloadJson());
        if (before.getStatus() != GateStatus.TAKEOVER_IN_PROGRESS
                || !(previous.get(SESSION_ID) instanceof String session) || session.isBlank()
                || !session.equals(receipt.get(SESSION_ID)) || !requestId.equals(receipt.get(COMPLETION_REQUEST_ID))
                || !caller.equals(receipt.get("takeover_completed_by"))
                || !completionMode.apiValue().equals(receipt.get("takeover_completion_mode"))) {
            return null;
        }
        if (completionMode.approvesGate()) {
            return observed.getStatus() == GateStatus.APPROVED ? RunStatus.QUEUED : null;
        }
        return HumanApprovalContract.isAssigneePhase(observed.getStatus())
                && observed.getStatus().name().equals(originPhase(previous)) ? RunStatus.WAITING_GATE : null;
    }

    private Map<String, Object> payload(String raw) {
        try {
            var parsed = json.parseMap(raw);
            return parsed == null ? Map.of() : parsed;
        } catch (ValidationException invalid) {
            return Map.of();
        }
    }

    private Object originPhase(Map<String, Object> payload) {
        return payload.get("takeover") instanceof Map<?, ?> takeover ? takeover.get("origin_approval_phase") : null;
    }
}
