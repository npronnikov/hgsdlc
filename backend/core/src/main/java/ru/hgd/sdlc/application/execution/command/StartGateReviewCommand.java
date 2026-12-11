package ru.hgd.sdlc.application.execution.command;

import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import java.util.UUID;

public record StartGateReviewCommand(
        Long expectedGateVersion,
        GateReviewVerdict initialVerdict,
        String comment,
        ReworkGateCommand rework,
        UUID clientRequestId
) {}
