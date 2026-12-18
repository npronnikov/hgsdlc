package ru.hgd.sdlc.bootstrap.notifications;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.project.port.in.ProjectSettingsCommands;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class NotificationWorkflowUnlockTest {
    @Test
    void waitingHookConsumerCanDecideGateBeforeAcknowledging() throws Exception {
        var lock = new RunWorkflowLockService();
        var context = new NotificationContextAdapter(mock(ExecutionRunRepository.class), mock(ProjectQueries.class), mock(ProjectSettingsCommands.class), lock);
        var delivery = mock(HookDispatchService.class);
        var dispatcher = new AfterCommitHookDispatcher(delivery, context);
        UUID run = UUID.randomUUID();
        var ids = List.of(UUID.randomUUID());
        when(delivery.enqueue(run, WebhookEvent.GATE_WAITING)).thenReturn(ids);
        var accepted = new AtomicBoolean();
        try (var pool = Executors.newSingleThreadExecutor()) {
            doAnswer(call -> {
                // Models an outbound consumer calling the synchronous Gate decision path.
                var decision = pool.submit(() -> lock.withLock(run, () -> accepted.set(true)));
                decision.get(2, TimeUnit.SECONDS);
                return null;
            }).when(delivery).deliver(ids);
            lock.withLock(run, () -> dispatcher.dispatch(run, WebhookEvent.GATE_WAITING));
            assertThat(accepted).isTrue();
        }
    }
}
