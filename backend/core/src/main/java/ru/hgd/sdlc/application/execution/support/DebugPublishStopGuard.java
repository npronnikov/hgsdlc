package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

public class DebugPublishStopGuard {
    private final ExecutionAuditEventRepository audits;
    private final RunRepositoryRepository repositories;

    public DebugPublishStopGuard(ExecutionAuditEventRepository audits, RunRepositoryRepository repositories) {
        this.audits = audits;
        this.repositories = repositories;
    }

    public void requirePublishNotStarted(RunEntity run) {
        if (!run.isDebugMode()) {
            return;
        }
        var runId = run.getId();
        boolean started = audits.existsByRunIdAndEventType(runId, "publish_started")
                || audits.existsByRunIdAndEventType(runId, "publish_target_push_started")
                || run.getPublishStatus() == RunPublishStatus.RUNNING
                || repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId).stream()
                        .anyMatch(repository -> repository.getPushStatus() != RunPublishStatus.PENDING
                                && repository.getPushStatus() != RunPublishStatus.SKIPPED);
        if (started) {
            throw new ConflictException("PUBLISH_ALREADY_STARTED");
        }
    }
}
