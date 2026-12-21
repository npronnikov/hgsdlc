package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerLifecycle;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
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
    private final AuthorizationViews authorization = mock(AuthorizationViews.class);
    private final RunOwnerLifecycle owner = mock(RunOwnerLifecycle.class);
    private final ActivityRequestContextPort requestContext = mock(ActivityRequestContextPort.class);
    private final RoutedRunContinuation continuation =
            new RoutedRunContinuation(authorization, owner, requestContext);
    private final User user = User.builder().username("alice").build();

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"COMPLETED", "FAILED", "CANCELLED"})
    void resumeOfAFinishedRunIsLeftOnTheRequestAsARequestWithoutEffect(RunStatus status) {
        RunView run = run(status);
        when(authorization.requireRunOperateSnapshot(run.id(), user)).thenReturn(run);

        RunView resumed = continuation.resumeRun(run.id(), user, null);

        assertThat(resumed).isSameAs(run);
        // запуск всё равно будят, как прежде: отметка войдёт в журнал только у успешного ответа
        verify(owner).resume(same(run.id()), anyLong(), same(user), isNull());
        verify(requestContext).markNoEffect("run_already_finished",
                "Run is already finished: " + status.name().toLowerCase(Locale.ROOT));
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"WAITING_GATE", "QUEUED", "CRASHED"})
    void resumeOfARunThatCanBeContinuedIsNotMarked(RunStatus status) {
        RunView run = run(status);
        when(authorization.requireRunOperateSnapshot(run.id(), user)).thenReturn(run);

        continuation.resumeRun(run.id(), user, null);

        verify(requestContext, never()).markNoEffect(any(), any());
    }

    @Test
    void publishRetryOfACompletedRunIsLeftOnTheRequestWithoutReachingTheOwner() {
        RunView run = run(RunStatus.COMPLETED);
        when(authorization.requireRunOperateSnapshot(run.id(), user)).thenReturn(run);

        RunView retried = continuation.retryPublish(run.id(), user, null);

        assertThat(retried).isSameAs(run);
        verifyNoInteractions(owner);
        verify(requestContext).markNoEffect("run_already_finished", "Run is already finished: completed");
    }

    @Test
    void publishRetryOfAWaitingRunIsNotMarked() {
        RunView run = run(RunStatus.PUBLISH_FAILED);
        when(authorization.requireRunOperateSnapshot(run.id(), user)).thenReturn(run);

        continuation.retryPublish(run.id(), user, null);

        verify(owner).retryPublish(same(run.id()), anyLong(), same(user), isNull());
        verify(requestContext, never()).markNoEffect(any(), any());
    }

    private static RunView run(RunStatus status) {
        return RuntimeViewMapper.run(RunEntity.builder().id(UUID.randomUUID()).projectId(UUID.randomUUID())
                .status(status).resourceVersion(3L).build());
    }
}
