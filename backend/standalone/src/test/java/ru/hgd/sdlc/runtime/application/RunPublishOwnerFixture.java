package ru.hgd.sdlc.runtime.application;

import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository.PushIntent;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Test ports for the owner fence, persisted push receipt and remote Git ref. */
final class RunPublishOwnerFixture {
    private static final Identity OWNER = new Identity("publish-test-worker", UUID.randomUUID());
    final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final Map<String, PushIntent> intents = new HashMap<>();
    private final Map<String, String> remoteHeads = new HashMap<>();

    RunPublishOwnerFixture(ExecutionRunRepository runs, PublishPipelineTxService pipeline,
            RunRepositoryRepository repositories, RunBranchSyncService git) {
        when(queue.findOwnedRun(eq(OWNER), any(UUID.class))).thenAnswer(call -> runs.findById(call.getArgument(1))
                .map(run -> new RunWorkerQueueRepository.OwnedRun(work(run), run.getStatus())));
        when(pipeline.applyOwnedPublishStep(any(RunWork.class), any())).thenAnswer(call -> {
            RunWork fence = call.getArgument(0);
            var run = runs.findById(fence.runId()).orElseThrow();
            assertEquals(work(run), fence);
            Consumer<PublishPipelineTxService> update = call.getArgument(1);
            update.accept(pipeline);
            return run;
        });
        when(repositories.findPushIntent(any(UUID.class), anyString())).thenAnswer(call ->
                Optional.ofNullable(intents.get(call.getArgument(1))));
        when(pipeline.reserveOwnedPush(any(RunWork.class), anyString(), anyString(), nullable(String.class)))
                .thenAnswer(call -> {
                    String alias = call.getArgument(1);
                    var intent = new PushIntent(call.getArgument(2), call.getArgument(3), RunPublishStatus.RUNNING, 1);
                    intents.put(alias, intent);
                    return Optional.of(intent);
                });
        when(pipeline.finishOwnedPush(any(RunWork.class), anyString(), any(PushIntent.class), any(RunPublishStatus.class)))
                .thenAnswer(call -> {
                    String alias = call.getArgument(1);
                    PushIntent intent = call.getArgument(2);
                    assertEquals(intents.get(alias), intent);
                    intents.put(alias, new PushIntent(intent.commitSha(), intent.expectedRemoteSha(), call.getArgument(3),
                            intent.repositoryVersion() + 1));
                    return true;
                });
        when(git.readRemoteHead(any(RunEntity.class), any(RunRepositoryWorkspace.class), eq("origin"), anyString()))
                .thenAnswer(call -> {
                    RunEntity run = call.getArgument(0);
                    RunRepositoryWorkspace repository = call.getArgument(1);
                    String initial = run.getPublishMode() == RunPublishMode.DIRECT_PUSH ? "a".repeat(40) : null;
                    return Optional.ofNullable(remoteHeads.getOrDefault(repository.alias(), initial));
                });
        doAnswer(call -> {
            RunRepositoryWorkspace repository = call.getArgument(1);
            remoteHeads.put(repository.alias(), call.getArgument(4));
            return null;
        }).when(git).pushCommitWithLease(any(RunEntity.class), any(RunRepositoryWorkspace.class), eq("origin"),
                anyString(), anyString(), nullable(String.class), anyBoolean());
    }

    static RunWork work(RunEntity run) {
        return new RunWork(run.getId(), OWNER.workerId(), OWNER.incarnationId(), run.getResourceVersion(),
                run.getCurrentNodeId(), null);
    }

    void seedIntent(String alias, String commitSha, String expectedRemoteSha, RunPublishStatus status) {
        intents.put(alias, new PushIntent(commitSha, expectedRemoteSha, status, 1));
    }
}
