package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload.VisibleArtifact;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.UUID;

public interface RunOwnerDataQueryUseCase {
    GateChangesResult findGateChanges(UUID gateId, User user, String authorization);

    GateDiffResult findReviewDiff(UUID gateId, String path, String reviewHeadSha, Long expectedGateVersion, User user);

    GateDiffResult findGateDiff(UUID gateId, String path, String reviewHeadSha, User user, String authorization);

    List<RunPrStateView> findRunPrStates(UUID runId, User user, String authorization);

    UUID requireDownloadRun(UUID gateId, User user);

    List<VisibleArtifact> visibleGateArtifacts(UUID runId, UUID gateId, long gateVersion, User user);

    /** The caller owns the returned stream, including when a downstream response is cancelled. */
    ArtifactDownload openArtifactDownload(UUID runId, UUID gateId, UUID artifactVersionId, long expectedGateVersion,
                                          User user, String authorization);

    ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId, User user, String authorization);

    /** Returns false only when the owner explicitly lacks streaming support, before writing any bytes. */
    boolean tryStreamNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source, User user,
            String authorization, OutputStream output) throws IOException;

    NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source, User user,
            String authorization);
}
