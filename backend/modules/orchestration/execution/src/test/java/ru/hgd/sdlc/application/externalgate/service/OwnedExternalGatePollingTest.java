package ru.hgd.sdlc.application.externalgate.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class OwnedExternalGatePollingTest {
    @Test
    void scheduledPollProcessesOnePageAndResumesUntilTheCursorWraps() {
        var owner = new Identity("gate-worker", UUID.randomUUID());
        var session = mock(WorkerRegistrationSession.class);
        var queue = mock(RunWorkerQueueRepository.class);
        var gates = mock(OwnedExternalGateWorker.class);
        var dispatcher = mock(OwnedRunDispatcher.class);
        var context = mock(ScheduledJobHandler.Context.class);
        var polling = new OwnedExternalGatePolling(session, queue, new RunActivityRegistry(), gates, dispatcher);
        when(session.identity()).thenReturn(owner);
        when(session.acceptsWork()).thenReturn(true);
        when(context.ownsLease()).thenReturn(true);
        var firstPage = IntStream.rangeClosed(1, 100)
                .mapToObj(index -> new RunWork(new UUID(0, index), owner.workerId(), owner.incarnationId(), 1, null, null))
                .toList();
        var lastPage = IntStream.rangeClosed(101, 102)
                .mapToObj(index -> new RunWork(new UUID(0, index), owner.workerId(), owner.incarnationId(), 1, null, null))
                .toList();
        when(queue.findOwnedDueExternalGatePolls(owner, null, 100)).thenReturn(firstPage, List.of());
        when(queue.findOwnedDueExternalGatePolls(owner, firstPage.getLast().runId(), 100)).thenReturn(lastPage);

        assertEquals(100L, WorkerSchedulerFence.run(context, polling::pollScheduled).processed());
        verify(queue).findOwnedDueExternalGatePolls(owner, null, 100);
        verifyNoMoreInteractions(queue);
        for (var work : firstPage) {
            verify(gates).poll(work);
            verify(dispatcher).wake(work.runId());
        }
        verifyNoMoreInteractions(gates, dispatcher);

        assertEquals(2L, WorkerSchedulerFence.run(context, polling::pollScheduled).processed());
        verify(queue).findOwnedDueExternalGatePolls(owner, firstPage.getLast().runId(), 100);
        verifyNoMoreInteractions(queue);
        for (var work : lastPage) {
            verify(gates).poll(work);
            verify(dispatcher).wake(work.runId());
        }
        verifyNoMoreInteractions(gates, dispatcher);

        assertEquals(0L, WorkerSchedulerFence.run(context, polling::pollScheduled).processed());
        verify(queue, times(2)).findOwnedDueExternalGatePolls(owner, null, 100);
        verifyNoMoreInteractions(queue, gates, dispatcher);
    }
}
