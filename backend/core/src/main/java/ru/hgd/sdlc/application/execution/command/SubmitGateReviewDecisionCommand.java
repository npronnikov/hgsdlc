package ru.hgd.sdlc.application.execution.command;

import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import java.util.UUID;

public record SubmitGateReviewDecisionCommand(Long expectedCycleVersion, TeamRole reviewerRole,
        GateReviewVerdict verdict, String comment, UUID clientRequestId) {}
