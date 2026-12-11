package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.model.ExecutionModelProfile;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WorkerModelCatalogStore {
    record Selection(ExecutionModelProfile profile, long settingsRevision) {}

    record CatalogModels(List<AcpModelInfo> models, String profileKey, String executionProfileKey,
                         String profileRevision, long catalogRevision, long settingsRevision) {
        public CatalogModels {
            models = List.copyOf(models);
        }
    }

    record Claim(Selection selection, UUID attemptId, Identity worker) {}

    enum Outcome { PUBLISH, FAILED, BUSY }

    Optional<CatalogModels> readOrRequest(Selection selection);

    /** These locks are held until Run creation commits. Placement locks workers between the two calls. */
    void lockSettingsForConfirmation(CatalogModels prepared);

    void lockSnapshotForConfirmation(CatalogModels prepared);

    Optional<Claim> claim(Selection selection, Identity worker, Duration heartbeatTimeout);

    boolean finish(Claim claim, Outcome outcome, List<AcpModelInfo> models, Duration heartbeatTimeout);
}
