package ru.hgd.sdlc.application.dashboard.port.out;

import ru.hgd.sdlc.application.dashboard.result.OverviewResult;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewActor;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Authorized aggregate/facts read in the caller's transaction by the relevant domain owners. */
public interface OverviewReadModel {
    Snapshot read(OverviewActor actor, Instant since, int recentLimit);

    record Snapshot(long activeRuns, long publishedFlows, long draftFlows, long auditEvents, long failedRuns,
                    List<OverviewResult.RecentRunItem> recentRuns, List<Gate> gates) {}
    record Gate(UUID id, UUID runId, String nodeId, String kind, String status, String assigneeRole, Instant openedAt) {}
}
