package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.CodingAgents;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WorkerModelCatalogStore {
    record Selection(String codingAgent, String executionProfileKey, long settingsRevision) {
        public Selection {
            if (!CodingAgents.isSupported(codingAgent)) {
                throw new IllegalArgumentException("Unsupported coding agent");
            }
        }

        public String catalogKey() {
            return WorkerModelCatalogStore.catalogKey(codingAgent);
        }
    }

    record CatalogModels(List<AcpModelInfo> models, String profileKey, String executionProfileKey,
                         String profileRevision, long catalogRevision, long settingsRevision) {
        public CatalogModels {
            models = List.copyOf(models);
        }
    }

    record Claim(Selection selection, long configurationRevision, UUID attemptId, Identity worker) {}

    enum Outcome { PUBLISH, FAILED, BUSY }
    enum RefreshReason { MANUAL, MISSING_SNAPSHOT }
    enum CheckState { WAITING_FOR_WORKER, WAITING_FOR_SETTINGS, QUEUED, RUNNING, SUCCEEDED, FAILED, SUPERSEDED }
    record CheckStatus(UUID checkId, CheckState state, String workerId, int modelCount, String errorCode) {}

    record Lookup(Optional<CatalogModels> snapshot, Optional<UUID> checkId) {}

    static String catalogKey(String codingAgent) {
        return "agent:" + codingAgent;
    }

    /** Latest successful publication, including one made by another worker. Zero when no snapshot exists. */
    long publishedRevision(String codingAgent);

    Lookup readOrRequest(Selection selection);

    Optional<CatalogModels> read(Selection selection);

    Optional<CheckStatus> requestCheck(Selection selection, RefreshReason reason, Duration heartbeatTimeout);

    CheckStatus checkStatus(Selection selection, UUID checkId, Duration heartbeatTimeout);

    /** These locks are held until Run creation commits. Placement locks workers between the two calls. */
    void lockSettingsForConfirmation(CatalogModels prepared);

    void lockSnapshotForConfirmation(CatalogModels prepared);

    void clearConfiguration(String codingAgent);

    boolean invalidateMissingModel(String catalogKey, long catalogRevision, String modelId);

    Optional<Claim> claim(Selection selection, Identity worker, Duration heartbeatTimeout);

    Optional<Claim> claim(Selection selection, Identity worker, Duration heartbeatTimeout, UUID checkId);

    default boolean finish(Claim claim, Outcome outcome, List<AcpModelInfo> models, Duration heartbeatTimeout) {
        return finish(claim, outcome, models, heartbeatTimeout, null);
    }

    boolean finish(Claim claim, Outcome outcome, List<AcpModelInfo> models, Duration heartbeatTimeout, String errorCode);
}
