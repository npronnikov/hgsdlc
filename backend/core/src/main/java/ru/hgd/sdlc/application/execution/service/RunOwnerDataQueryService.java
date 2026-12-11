package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.annotation.Value;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase;
import ru.hgd.sdlc.application.execution.port.out.LocalArtifactContentReader;
import ru.hgd.sdlc.application.execution.port.out.LocalNodeLogReader;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceReader;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.UUID;

public class RunOwnerDataQueryService implements RunOwnerDataQueryUseCase {
    private final AuthorizationService authorizationService;
    private final Optional<LocalArtifactContentReader> localArtifacts;
    private final Optional<LocalNodeLogReader> localLogs;
    private final RunOwnerWorkspaceReader ownerReader;
    private final boolean apiRole;

    public RunOwnerDataQueryService(AuthorizationService authorizationService,
            Optional<LocalArtifactContentReader> localArtifacts, Optional<LocalNodeLogReader> localLogs,
            Optional<RunOwnerWorkspaceReader> ownerReader, @Value("${hgsdlc.application.role:standalone}") String role) {
        this.authorizationService = authorizationService;
        this.localArtifacts = localArtifacts;
        this.localLogs = localLogs;
        this.ownerReader = ownerReader.orElse(null);
        this.apiRole = "api".equalsIgnoreCase(role.trim());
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
