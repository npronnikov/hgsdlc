package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import java.util.Optional;
import java.util.UUID;

public interface CurrentGateViewQuery {
    Optional<GateView> findCurrentGateView(UUID runId);
}
