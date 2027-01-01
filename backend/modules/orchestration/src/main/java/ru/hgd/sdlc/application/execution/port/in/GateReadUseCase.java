package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateChatView;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.result.GateWithChatResult;
import ru.hgd.sdlc.application.execution.result.InputGatePermissionsResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;

import java.util.List;
import java.util.UUID;

public interface GateReadUseCase extends CurrentGateReadUseCase, GateReadViews {
    List<GateWithChatResult> findGatesWithChatByRunId(UUID runId, User user);

    List<GateInstanceEntity> findGateInbox(User user);

    InputGatePermissionsResult findInputGatePermissions(UUID gateId, User user);

    @Transactional(readOnly = true)
    default List<GateChatView> findGatesWithChatViews(UUID runId, User user) {
        return findGatesWithChatByRunId(runId, user).stream().map(RuntimeViewMapper::gateChat).toList();
    }

    @Transactional(readOnly = true)
    default List<GateView> findGateInboxViews(User user) {
        return findGateInbox(user).stream().map(RuntimeViewMapper::gate).toList();
    }
}
