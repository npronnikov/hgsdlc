package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint.RepositoryCheckpoint;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.ArrayList;

@Service
public class ReworkCheckpointReader {
    private final CurrentRunLineService currentRunLine;
    private final RunRepositoryWorkspaceService repositoryWorkspaces;
    private final ExecutionAuditEventRepository auditEvents;
    private final JsonPayloads jsonPayloads;

    public ReworkCheckpointReader(CurrentRunLineService currentRunLine,
            RunRepositoryWorkspaceService repositoryWorkspaces, ExecutionAuditEventRepository auditEvents,
            JsonPayloads jsonPayloads) {
        this.currentRunLine = currentRunLine;
        this.repositoryWorkspaces = repositoryWorkspaces;
        this.auditEvents = auditEvents;
        this.jsonPayloads = jsonPayloads;
    }

    /** Bind the current target to existing checkpoint audit evidence without touching the worker workspace. */
    public Evidence freeze(RunEntity run, String targetNodeId) {
        if (!run.usesPerAttemptCheckpoints()) {
            throw new ConflictException("Per-attempt checkpoint is required");
        }
        var target = currentRunLine.latestActiveSucceeded(run.getId(), targetNodeId)
                .orElseThrow(() -> new ConflictException("No active successful revisit target: " + targetNodeId));
        String primarySha = TextUtil.trimToNull(target.getPreAttemptSha());
        String primaryRef = TextUtil.trimToNull(target.getCheckpointRef());
        if (primarySha == null || primaryRef == null) {
            throw new ConflictException("PRE_ATTEMPT_SHA_NOT_FOUND: target checkpoint is missing");
        }
        var repositories = repositoryWorkspaces.repositoriesForRun(run);
        var evidence = CheckpointAudit.read(auditEvents, jsonPayloads, run.getId(), target.getId());
        if (repositories.size() != evidence.size()) {
            throw new ConflictException("Checkpoint audit does not match the selected repositories");
        }
        var checkpoints = new ArrayList<RepositoryCheckpoint>();
        for (var repository : repositories) {
            boolean primary = repository == repositories.getFirst();
            String ref = CheckpointRefs.forRevisit(run, target, repository.alias(), primary, primaryRef);
            var expected = evidence.get(repository.alias());
            if (expected == null || !ref.equals(expected.ref())
                    || (primary && !primarySha.equals(expected.sha()))) {
                throw new ConflictException("Checkpoint audit does not match repository: " + repository.alias());
            }
            checkpoints.add(new RepositoryCheckpoint(repository.alias(), expected.sha(), ref,
                    repository.root().toString()));
        }
        var checkpoint = new RevisitCheckpoint(target.getId(), target.getResourceVersion(), targetNodeId, primarySha,
                primaryRef, checkpoints);
        return new Evidence(checkpoint, target.getAgentSessionId(), run.getRunSessionId());
    }

    public record Evidence(RevisitCheckpoint checkpoint, String targetAgentSessionId, String runSessionId) {}
}
