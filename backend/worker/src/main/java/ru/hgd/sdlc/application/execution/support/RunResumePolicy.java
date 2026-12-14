package ru.hgd.sdlc.application.execution.support;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.shared.ConflictException;

public class RunResumePolicy {
    private final AuthorizationService authorization;

    public RunResumePolicy(AuthorizationService authorization) {
        this.authorization = authorization;
    }

    @Transactional(readOnly = true)
    public void validateOwnedResume(RunWork work, User actor) {
        var run = authorization.requireRunOperate(work.runId(), actor);
        if (run.getResourceVersion() != work.resourceVersion()) {
            throw new ConflictException("Run changed before resume");
        }
        requireResumable(run);
    }

    public static void requireResumable(RunEntity run) {
        if (RunStartFailure.isNonRecoverable(run.getErrorCode())) {
            throw new ConflictException("Run start failed; create a new Run instead of continuing it");
        }
        if (run.isBenchmarkProtected() && run.getLaunchSource() != RunLaunchSource.BENCHMARK) {
            throw new ConflictException("Protected benchmark source Run cannot be resumed");
        }
        if (run.getClearedAt() != null) {
            throw new ConflictException("Run workspace was cleaned: run continuation is unavailable, restart the whole flow instead");
        }
    }
}
