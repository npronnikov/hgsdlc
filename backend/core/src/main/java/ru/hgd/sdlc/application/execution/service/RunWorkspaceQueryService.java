package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunWorkspaceQueryUseCase;
import ru.hgd.sdlc.application.execution.port.out.LocalRunCodeReader;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceReader;
import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.UUID;

public class RunWorkspaceQueryService implements RunWorkspaceQueryUseCase {
    private final AuthorizationService authorizationService;
    private final LocalRunCodeReader localRunCodeReader;
    private final RunOwnerWorkspaceReader ownerWorkspaceReader;
    private final String applicationRole;

    public RunWorkspaceQueryService(AuthorizationService authorizationService,
            Optional<LocalRunCodeReader> localRunCodeReader, Optional<RunOwnerWorkspaceReader> ownerWorkspaceReader,
            @Value("${hgsdlc.application.role:standalone}") String applicationRole) {
        this.authorizationService = authorizationService;
        this.localRunCodeReader = localRunCodeReader.orElse(null);
        this.ownerWorkspaceReader = ownerWorkspaceReader.orElse(null);
        this.applicationRole = applicationRole;
    }

    @Override
    @Transactional(readOnly = true)
    public RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user) {
        authorizationService.requireRunView(runId, user);
        return requireLocalRunCodeReader().listTree(runId, path);
    }

    @Override
    public RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user, String authorization) {
        if (ownerWorkspaceReader == null) {
            return findRunCodeTree(runId, path, user);
        }
        authorizationService.requireRunView(runId, user);
        return ownerWorkspaceReader.readTree(runId, path, authorization);
    }

    @Override
    @Transactional(readOnly = true)
    public RunCodeChangesResult findRunCodeChanges(UUID runId, User user) {
        authorizationService.requireRunView(runId, user);
        return requireLocalRunCodeReader().listChanges(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public RunFileDiffResult findRunFileDiff(UUID runId, String path, User user) {
        authorizationService.requireRunView(runId, user);
        return requireLocalRunCodeReader().buildFileDiff(runId, path);
    }

    @Override
    @Transactional(readOnly = true)
    public RunFileContentResult findRunFileContent(UUID runId, String path, User user) {
        authorizationService.requireRunView(runId, user);
        return requireLocalRunCodeReader().readFile(runId, path);
    }

    @Override
    @Transactional(readOnly = true)
    public RunRawFileResult findRunRawFile(UUID runId, String path, User user) {
        authorizationService.requireRunView(runId, user);
        return requireLocalRunCodeReader().readRawFile(runId, path);
    }

    @Override
    public RunCodeChangesResult findRunCodeChanges(UUID runId, User user, String authorization) {
        if (ownerWorkspaceReader == null) {
            return findRunCodeChanges(runId, user);
        }
        authorizationService.requireRunView(runId, user);
        return ownerWorkspaceReader.readChanges(runId, authorization);
    }

    @Override
    public RunFileDiffResult findRunFileDiff(UUID runId, String path, User user, String authorization) {
        if (ownerWorkspaceReader == null) {
            return findRunFileDiff(runId, path, user);
        }
        authorizationService.requireRunView(runId, user);
        return ownerWorkspaceReader.readDiff(runId, path, authorization);
    }

    @Override
    public RunFileContentResult findRunFileContent(UUID runId, String path, User user, String authorization) {
        if (ownerWorkspaceReader == null) {
            return findRunFileContent(runId, path, user);
        }
        authorizationService.requireRunView(runId, user);
        return ownerWorkspaceReader.readFile(runId, path, authorization);
    }

    @Override
    public RunRawFileResult findRunRawFile(UUID runId, String path, User user, String authorization) {
        if (ownerWorkspaceReader == null) {
            return findRunRawFile(runId, path, user);
        }
        authorizationService.requireRunView(runId, user);
        return ownerWorkspaceReader.readRawFile(runId, path, authorization);
    }

    private LocalRunCodeReader requireLocalRunCodeReader() {
        if ("api".equalsIgnoreCase(applicationRole.trim()) || localRunCodeReader == null) {
            throw new RunWorkerUnavailableException("Worker workspace is unavailable");
        }
        return localRunCodeReader;
    }
}
