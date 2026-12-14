package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@Service
public class OwnedHumanTakeover {
    private final AuthorizationService authorization;
    private final GateDecisionPolicyService policy;
    private final HumanTakeoverService takeover;

    public OwnedHumanTakeover(AuthorizationService authorization, GateDecisionPolicyService policy, HumanTakeoverService takeover) {
        this.authorization = authorization;
        this.policy = policy;
        this.takeover = takeover;
    }

    public GateActionResult start(RunWork work, UUID gateId, StartTakeoverCommand command, User user) {
        authorization.requireGateRespond(gateId, user);
        policy.validateStartTakeoverCommand(command);
        return takeover.startOwnedTakeover(work, gateId, command, user);
    }

    public GateActionResult complete(RunWork work, UUID gateId, CompleteTakeoverCommand command, User user) {
        authorization.requireGateRespond(gateId, user);
        policy.validateCompleteTakeoverCommand(command);
        return takeover.completeOwnedTakeover(work, gateId, command, user);
    }
}
