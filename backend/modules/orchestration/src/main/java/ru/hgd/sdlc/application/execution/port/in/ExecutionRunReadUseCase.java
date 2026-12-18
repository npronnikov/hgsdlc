package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import org.springframework.transaction.annotation.Transactional;
import java.util.LinkedHashMap;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionRunReadUseCase extends RunContextReadUseCase, RuntimeReadViews {
    RunEntity findRun(UUID runId);

    List<RunEntity> findDebugRuns(String canonicalName, int limit, User user);

    // The caller supplies the IDs from an authorized run page.
    Map<UUID, List<RunRepositoryEntity>> findRunRepositoriesByRunIds(Collection<UUID> runIds);

    Map<UUID, GateInstanceEntity> findCurrentGates(Collection<UUID> runIds);

    List<NodeExecutionEntity> findNodeExecutions(UUID runId);

    Optional<String> findRunWorkerId(UUID runId);

    List<String> retryableNodeErrorCodes();

    RunLaunchParams findRunLaunchParams(UUID runId);

    @Transactional(readOnly = true)
    default RunView findRunView(UUID runId) {
        return RuntimeViewMapper.run(findRun(runId));
    }

    @Transactional(readOnly = true)
    default List<RunView> findDebugRunViews(String canonicalName, int limit, User user) {
        return findDebugRuns(canonicalName, limit, user).stream().map(RuntimeViewMapper::run).toList();
    }

    @Transactional(readOnly = true)
    default Map<UUID, GateView> findCurrentGateViews(Collection<UUID> runIds) {
        Map<UUID, GateView> views = new LinkedHashMap<>();
        findCurrentGates(runIds).forEach((runId, gate) -> views.put(runId, RuntimeViewMapper.gate(gate)));
        return views;
    }

    @Transactional(readOnly = true)
    default Map<UUID, List<RepositoryView>> findRepositoryViewsByRunIds(Collection<UUID> runIds) {
        Map<UUID, List<RepositoryView>> views = new LinkedHashMap<>();
        findRunRepositoriesByRunIds(runIds).forEach((runId, repositories) ->
                views.put(runId, repositories.stream().map(RuntimeViewMapper::repository).toList()));
        return views;
    }

    @Transactional(readOnly = true)
    default List<NodeView> findNodeViews(UUID runId) {
        return findNodeExecutions(runId).stream().map(RuntimeViewMapper::node).toList();
    }
}
