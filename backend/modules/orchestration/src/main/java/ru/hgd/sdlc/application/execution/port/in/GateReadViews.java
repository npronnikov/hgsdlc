package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateChatView;
import ru.hgd.sdlc.application.execution.result.InputGatePermissionsResult;
import ru.hgd.sdlc.domain.auth.User;
import java.util.List;
import java.util.UUID;

public interface GateReadViews extends CurrentGateViewQuery {
    List<GateChatView> findGatesWithChatViews(UUID runId, User user);
    List<GateView> findGateInboxViews(User user);
    InputGatePermissionsResult findInputGatePermissions(UUID gateId, User user);
}
