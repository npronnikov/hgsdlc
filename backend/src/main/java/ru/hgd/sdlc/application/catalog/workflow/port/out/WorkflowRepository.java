package ru.hgd.sdlc.application.catalog.workflow.port.out;

import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WorkflowRepository {
    Optional<FlowVersion> findFirstByCanonicalNameAndStatus(String canonicalName, FlowStatus status);

    Optional<FlowVersion> findFirstByCanonicalName(String canonicalName);

    Optional<FlowVersion> findFirstByFlowIdAndStatusOrderBySavedAtDesc(String flowId, FlowStatus status);

    Optional<FlowVersion> findFirstByFlowIdAndVersionOrderBySavedAtDesc(String flowId, String version);

    List<FlowVersion> findByFlowIdOrderBySavedAtDesc(String flowId);

    List<FlowVersion> findAllByOrderBySavedAtDesc();

    List<FlowVersion> queryLatestForCatalog(
            String search,
            String codingAgent,
            String teamCode,
            String scope,
            String platformCode,
            String flowKind,
            String riskLevel,
            String lifecycleStatus,
            String tag,
            String status,
            String version,
            Boolean hasDescription,
            Instant cursorSavedAt,
            UUID cursorId,
            int limit
    );

    FlowVersion save(FlowVersion flowVersion);

    FlowVersion saveAndFlush(FlowVersion flowVersion);

    void delete(FlowVersion flowVersion);
}
