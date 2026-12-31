package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.annotation.Value;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalArtifactContentReader;
import ru.hgd.sdlc.application.execution.port.out.LocalArtifactDownloadReader;
import ru.hgd.sdlc.application.execution.port.out.LocalGateReviewReader;
import ru.hgd.sdlc.application.execution.port.out.LocalNodeLogReader;
import ru.hgd.sdlc.application.execution.port.out.LocalRunPrStateReader;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceReader;
import ru.hgd.sdlc.application.execution.port.out.RunPrObservationReader;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload.VisibleArtifact;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class RunOwnerDataQueryService implements RunOwnerDataQueryUseCase {
    private final RunAccess authorizationService;
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gates;
    private final HumanApprovalContract approvalContract;
    private final Optional<LocalGateReviewReader> localGateReviews;
    private final Optional<LocalRunPrStateReader> localPrStates;
    private final RunPrObservationReader observations;
    private final Optional<LocalArtifactContentReader> localArtifacts;
    private final Optional<LocalArtifactDownloadReader> localDownloads;
    private final GateArtifactSelection selections;
    private final Optional<LocalNodeLogReader> localLogs;
    private final RunOwnerWorkspaceReader ownerReader;
    private final boolean apiRole;

    public RunOwnerDataQueryService(RunAccess authorizationService, ExecutionRunRepository runs,
            ExecutionGateInstanceRepository gates, HumanApprovalContract approvalContract,
            Optional<LocalGateReviewReader> localGateReviews, Optional<LocalRunPrStateReader> localPrStates,
            Optional<LocalArtifactContentReader> localArtifacts, Optional<LocalNodeLogReader> localLogs,
            Optional<LocalArtifactDownloadReader> localDownloads, GateArtifactSelection selections,
            Optional<RunOwnerWorkspaceReader> ownerReader, RunPrObservationReader observations,
            @Value("${hgsdlc.application.role:standalone}") String role) {
        this.authorizationService = authorizationService;
        this.runs = runs;
        this.gates = gates;
        this.approvalContract = approvalContract;
        this.localGateReviews = localGateReviews;
        this.localPrStates = localPrStates;
        this.observations = observations;
        this.localArtifacts = localArtifacts;
        this.localDownloads = localDownloads;
        this.selections = selections;
        this.localLogs = localLogs;
        this.ownerReader = ownerReader.orElse(null);
        this.apiRole = "api".equalsIgnoreCase(role.trim());
    }

    @Override
    public GateChangesResult findGateChanges(UUID gateId, User user, String authorization) {
        var gate = authorizationService.requireGateRespond(gateId, user);
        if (ownerReader != null) {
            return ownerReader.readGateChanges(gate.getRunId(), gateId, authorization);
        }
        return findGateChanges(gateId, user);
    }

    public GateChangesResult findGateChanges(UUID gateId, User user) {
        requireGateView(gateId, user);
        return requireLocalReader(localGateReviews).collectGateChanges(gateId, user);
    }

    @Override
    public GateDiffResult findGateDiff(UUID gateId, String path, String reviewHeadSha, User user, String authorization) {
        var gate = authorizationService.requireGateRespond(gateId, user);
        if (ownerReader != null) {
            return ownerReader.readGateDiff(gate.getRunId(), gateId, path, reviewHeadSha, authorization);
        }
        return findGateDiff(gateId, path, reviewHeadSha, user);
    }

    public GateDiffResult findGateDiff(UUID gateId, String path, String reviewHeadSha, User user) {
        requireGateView(gateId, user);
        return requireLocalReader(localGateReviews).buildGateDiff(gateId, path, reviewHeadSha, user);
    }

    public GateInstanceEntity requireGateView(UUID gateId, User user) {
        var gate = gates.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        var run = authorizationService.requireRunView(gate.getRunId(), user);
        if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) {
            approvalContract.requireRun(run);
            approvalContract.requireGate(gate);
        }
        return gate;
    }

    @Override
    public List<RunPrStateView> findRunPrStates(UUID runId, User user, String authorization) {
        authorizationService.requireRunView(runId, user);
        var observation = observations.find(runId);
        if (observation.isPresent()) {
            return observation.orElseThrow();
        }
        if (ownerReader != null) {
            return ownerReader.readPrStates(runId, authorization);
        }
        var reader = requireLocalReader(localPrStates);
        if (runs.findById(runId).isEmpty()) {
            throw new NotFoundException("Run not found: " + runId);
        }
        return reader.fetchPrStates(runId);
    }

    @Override
    public UUID requireDownloadRun(UUID gateId, User user) {
        return requireGateView(gateId, user).getRunId();
    }

    @Override
    public List<VisibleArtifact> visibleGateArtifacts(UUID runId, UUID gateId, long gateVersion, User user) {
        if (!runId.equals(requireDownloadRun(gateId, user))) {
            throw new NotFoundException("Gate not found");
        }
        return selections.visible(runId, gateId, gateVersion);
    }

    @Override
    public ArtifactDownload openArtifactDownload(UUID runId, UUID gateId, UUID artifactVersionId, long expectedGateVersion,
                                                 User user, String authorization) {
        var before = requireDownload(runId, gateId, artifactVersionId, expectedGateVersion, user);
        var download = ownerReader == null
                ? requireLocalReader(localDownloads).openDownload(runId, gateId, artifactVersionId, expectedGateVersion)
                : ownerReader.openArtifactDownload(runId, gateId, artifactVersionId, expectedGateVersion, authorization);
        try {
            var after = requireDownload(runId, gateId, artifactVersionId, expectedGateVersion, user);
            if (!before.equals(after) || !after.filename().equals(download.filename()) || after.size() != download.size()) {
                throw new ArtifactDownload.Failure(ArtifactDownload.Reason.ARTIFACT_VERSION_MISMATCH);
            }
            return download;
        } catch (RuntimeException | Error failure) {
            try {
                download.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private GateArtifactSelection.Selection requireDownload(UUID runId, UUID gateId, UUID artifactVersionId,
                                                            long expectedGateVersion, User user) {
        GateInstanceEntity gate = requireGateView(gateId, user);
        if (!runId.equals(gate.getRunId())) {
            throw new NotFoundException("Gate not found");
        }
        return selections.require(runId, gateId, artifactVersionId, expectedGateVersion);
    }

    @Override
    public ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId, User user, String authorization) {
        authorizationService.requireRunView(runId, user);
        if (ownerReader != null) {
            return ownerReader.readArtifact(runId, artifactVersionId, authorization);
        }
        return findArtifactContent(runId, artifactVersionId);
    }

    public ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId) {
        return requireLocalReader(localArtifacts).readArtifact(runId, artifactVersionId);
    }

    @Override
    public boolean tryStreamNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source, User user,
            String authorization, OutputStream output) throws IOException {
        authorizationService.requireRunView(runId, user);
        if (ownerReader != null) {
            return ownerReader.tryStreamNodeLog(runId, nodeExecutionId, offset, source, authorization, output);
        }
        var reader = requireLocalReader(localLogs);
        NodeLogStream.write(output, reader.openWindow(runId, nodeExecutionId, offset, source));
        return true;
    }

    @Override
    public NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source, User user,
            String authorization) {
        authorizationService.requireRunView(runId, user);
        if (ownerReader != null) {
            return ownerReader.readNodeLog(runId, nodeExecutionId, offset, source, authorization);
        }
        return findNodeLog(runId, nodeExecutionId, offset, source);
    }

    public NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source) {
        return requireLocalReader(localLogs).readNodeLog(runId, nodeExecutionId, offset, source);
    }

    private <T> T requireLocalReader(Optional<T> reader) {
        if (apiRole || reader.isEmpty()) {
            throw new RunWorkerUnavailableException("Worker workspace is unavailable");
        }
        return reader.get();
    }
}
