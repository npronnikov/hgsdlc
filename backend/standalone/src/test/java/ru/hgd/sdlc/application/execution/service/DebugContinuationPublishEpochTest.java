package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.runtime.support.RunRepositoryWorkspaceFixture;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DebugContinuationPublishEpochTest {
    @Test
    void oldQueuedPublishCannotPublishResumedLine() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).status(RunStatus.WAITING_PUBLISH)
                .debugContinuationEpoch(0).build();
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        when(runs.findById(runId)).thenAnswer(invocation -> Optional.of(run));
        PublishPipelineTxService pipeline = mock(PublishPipelineTxService.class);
        List<Runnable> queue = new ArrayList<>();
        RunWorkflowLockService locks = new RunWorkflowLockService();
        RunPublishService publish = new RunPublishService(runs, null, pipeline, null, null,
                queue::add, null, null, null, null, RunRepositoryWorkspaceFixture.singleRepository(null), null, null, null, null,
                null, null, null, null, locks);
        DebugWorkerEpochService epochs = new DebugWorkerEpochService(runs);
        publish.setEpochCoordination(epochs);

        publish.dispatchPublish(runId);
        assertFalse(epochs.isQuiescent(runId));
        run.setDebugContinuationEpoch(1);
        queue.removeFirst().run();

        verify(pipeline, never()).markPublishRunning(runId);
        assertTrue(epochs.isQuiescent(runId));
    }
}
