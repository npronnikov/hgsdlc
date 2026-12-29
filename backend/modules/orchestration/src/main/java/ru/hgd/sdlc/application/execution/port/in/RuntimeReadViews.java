package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.domain.auth.User;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Detached public runtime read contract. The owner retains all managed persistence state. */
public interface RuntimeReadViews extends RunContextReadViews {
    RunView findRunView(UUID runId);
    List<RunView> findDebugRunViews(String canonicalName, int limit, User user);
    // The caller supplies an authorized Run page. The current Gate is filtered for the viewer.
    Map<UUID, GateView> findCurrentGateViews(List<RunView> runs, User user);
    Map<UUID, List<RepositoryView>> findRepositoryViewsByRunIds(Collection<UUID> runIds);
    List<NodeView> findNodeViews(UUID runId);
    Optional<String> findRunWorkerId(UUID runId);
    List<String> retryableNodeErrorCodes();
    RunLaunchParams findRunLaunchParams(UUID runId);
}
