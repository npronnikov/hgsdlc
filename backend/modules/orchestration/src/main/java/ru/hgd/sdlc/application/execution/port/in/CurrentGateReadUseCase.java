package ru.hgd.sdlc.application.execution.port.in;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;

import java.util.Optional;
import java.util.UUID;

public interface CurrentGateReadUseCase extends CurrentGateViewQuery {
    Optional<GateInstanceEntity> findCurrentGate(UUID runId);

    @Transactional(readOnly = true)
    default Optional<GateView> findCurrentGateView(UUID runId) {
        return findCurrentGate(runId).map(RuntimeViewMapper::gate);
    }
}
