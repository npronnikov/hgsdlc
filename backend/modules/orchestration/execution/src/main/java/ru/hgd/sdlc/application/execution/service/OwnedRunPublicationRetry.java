package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

@Service
@RequiredArgsConstructor
public class OwnedRunPublicationRetry {
    private final AuthorizationService authorization;
    private final RunPublishService publication;

    public RunEntity retry(RunWork work, User actor) {
        authorization.requireRunOperate(work.runId(), actor);
        return publication.retryOwnedPublish(work, actor.getUsername());
    }
}
