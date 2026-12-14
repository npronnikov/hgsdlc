package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface LocalGateReviewReader {
    GateChangesResult collectGateChanges(UUID gateId, User user);

    GateDiffResult buildGateDiff(UUID gateId, String path, String reviewHeadSha, User user);
}
