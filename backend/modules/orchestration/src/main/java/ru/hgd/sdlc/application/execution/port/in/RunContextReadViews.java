package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ArtifactView;
import java.util.List;
import java.util.UUID;

public interface RunContextReadViews extends AuditReadViews, CurrentGateViewQuery {
    List<RepositoryView> findRepositoryViews(UUID runId);
    List<ArtifactView> findArtifactViews(UUID runId);
}
