package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerLifecycle;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RoutedRunContinuationTest {
    private final AuthorizationService authorization = mock(AuthorizationService.class);
    private final RunOwnerLifecycle owner = mock(RunOwnerLifecycle.class);
    private final ActivityRequestContextPort requestContext = mock(ActivityRequestContextPort.class);
    private final RoutedRunContinuation continuation =
            new RoutedRunContinuation(authorization, owner, requestContext);
    private final User user = User.builder().username("alice").build();

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"COMPLETED", "FAILED", "CANCELLED"})
    void resumeOfAFinishedRunIsLeftOnTheRequestAsARequestWithoutEffect(RunStatus status) {
        RunEntity run = run(status);
        when(authorization.requireRunOperate(run.getId(), user)).thenReturn(run);

        RunEntity resumed = continuation.resumeRun(run.getId(), user, null);

        assertThat(resumed).isSameAs(run);
        // запуск всё равно будят, как прежде: отметка войдёт в журнал только у успешного ответа
        verify(owner).resume(same(run.getId()), anyLong(), same(user), isNull());
        verify(requestContext).markNoEffect("run_already_finished",
                "Run is already finished: " + status.name().toLowerCase(Locale.ROOT));
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"WAITING_GATE", "QUEUED", "CRASHED"})
    void resumeOfARunThatCanBeContinuedIsNotMarked(RunStatus status) {
        RunEntity run = run(status);
        when(authorization.requireRunOperate(run.getId(), user)).thenReturn(run);

        continuation.resumeRun(run.getId(), user, null);

        verify(requestContext, never()).markNoEffect(any(), any());
    }

    @Test
    void publishRetryOfACompletedRunIsLeftOnTheRequestWithoutReachingTheOwner() {
        RunEntity run = run(RunStatus.COMPLETED);
        when(authorization.requireRunOperate(run.getId(), user)).thenReturn(run);

        RunEntity retried = continuation.retryPublish(run.getId(), user, null);

        assertThat(retried).isSameAs(run);
        verifyNoInteractions(owner);
        verify(requestContext).markNoEffect("run_already_finished", "Run is already finished: completed");
    }

    @Test
    void publishRetryOfAWaitingRunIsNotMarked() {
        RunEntity run = run(RunStatus.PUBLISH_FAILED);
        when(authorization.requireRunOperate(run.getId(), user)).thenReturn(run);

        continuation.retryPublish(run.getId(), user, null);

        verify(owner).retryPublish(same(run.getId()), anyLong(), same(user), isNull());
        verify(requestContext, never()).markNoEffect(any(), any());
    }

    private static RunEntity run(RunStatus status) {
        return RunEntity.builder().id(UUID.randomUUID()).projectId(UUID.randomUUID()).status(status).build();
    }
}
