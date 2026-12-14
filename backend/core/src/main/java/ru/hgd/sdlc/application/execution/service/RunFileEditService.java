package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.annotation.Value;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunFileEditUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalRunCodeWriter;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceWriter;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.support.GateAssigneePolicy;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class RunFileEditService implements RunFileEditUseCase {
    private final AuthorizationService authorization;
    private final ExecutionGateInstanceRepository gates;
    private final GateAssigneePolicy assignees;
    private final LocalRunCodeWriter localWriter;
    private final RunOwnerWorkspaceWriter ownerWriter;
    private final boolean apiRole;

    public RunFileEditService(AuthorizationService authorization, ExecutionGateInstanceRepository gates,
            GateAssigneePolicy assignees, Optional<LocalRunCodeWriter> localWriter,
            Optional<RunOwnerWorkspaceWriter> ownerWriter,
            @Value("${hgsdlc.application.role:standalone}") String applicationRole) {
        this.authorization = authorization;
        this.gates = gates;
        this.assignees = assignees;
        this.localWriter = localWriter.orElse(null);
        this.ownerWriter = ownerWriter.orElse(null);
        this.apiRole = "api".equalsIgnoreCase(applicationRole.trim());
    }

    @Override
    public SaveRunFileResult saveRunFile(UUID runId, String path, String content, String baseHash, User user) {
        requireFileEditAccess(runId, user);
        if (apiRole || localWriter == null) {
            throw new RunWorkerUnavailableException("Worker workspace is unavailable");
        }
        return localWriter.saveFile(runId, path, content, baseHash);
    }

    @Override
    public SaveRunFileResult saveRunFile(UUID runId, String path, String content, String baseHash, User user,
            String authorizationHeader) {
        if (ownerWriter == null) {
            return saveRunFile(runId, path, content, baseHash, user);
        }
        requireFileEditAccess(runId, user);
        return ownerWriter.saveFile(runId, path, content, baseHash, authorizationHeader);
    }

    private void requireFileEditAccess(UUID runId, User user) {
        authorization.requireRunOperate(runId, user);
        gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, List.of(
                GateStatus.AWAITING_ASSIGNEE_DECISION,
                GateStatus.REVIEW_IN_PROGRESS,
                GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION,
                GateStatus.TAKEOVER_IN_PROGRESS))
                .filter(gate -> gate.getGateKind() == GateKind.HUMAN_APPROVAL)
                .ifPresent(gate -> assignees.requireAssignee(gate, user));
    }
}
