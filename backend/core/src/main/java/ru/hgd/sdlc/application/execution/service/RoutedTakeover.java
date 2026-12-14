package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.TakeoverActions;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerTakeover;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public class RoutedTakeover implements TakeoverActions {
    private final AuthorizationService authorizationService;
    private final RunOwnerTakeover owner;
    private final TakeoverReplyRecovery recovery;

    public RoutedTakeover(AuthorizationService authorizationService, RunOwnerTakeover owner, TakeoverReplyRecovery recovery) {
        this.authorizationService = authorizationService;
        this.owner = owner;
        this.recovery = recovery;
    }

    @Override
    public TakeoverResult startTakeover(UUID gateId, StartTakeoverCommand command, User user, String authorization) {
        var gate = authorizationService.requireGateRespond(gateId, user);
        var request = new StartTakeoverCommand(command.expectedGateVersion(), command.comment(),
                command.takeoverMode(), UUID.randomUUID());
        try {
            return owner.startTakeover(gate.getRunId(), gateId, request, authorization);
        } catch (RunWorkerUnavailableException unknown) {
            return recovery.recover(gate, request.expectedGateVersion(), request.ownerRequestId(), user, null)
                    .orElseThrow(() -> unknown);
        }
    }

    @Override
    public TakeoverResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User user, String authorization) {
        var gate = authorizationService.requireGateRespond(gateId, user);
        var request = new CompleteTakeoverCommand(command.expectedGateVersion(), command.comment(),
                command.expectedRemoteHeadSha(), command.allowUnchangedTakeover(), command.completionMode(), UUID.randomUUID());
        try {
            return owner.completeTakeover(gate.getRunId(), gateId, request, authorization);
        } catch (RunWorkerUnavailableException unknown) {
            return recovery.recover(gate, request.expectedGateVersion(), request.ownerRequestId(), user,
                    request.completionMode()).orElseThrow(() -> unknown);
        }
    }
}
