package ru.hgd.sdlc.adapters.plugin.shared;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import ru.hgd.sdlc.adapters.plugin.agent.acp.OpenCodeSessionCleanup;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Job;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupSchedule;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkerWorkspaceCleanupExecutorTest {
    @TempDir
    Path temporary;

    private final WorkspaceCleanupQueue queue = mock(WorkspaceCleanupQueue.class);
    private final WorkerRegistrationSession session = mock(WorkerRegistrationSession.class);
    private final WorkerRegistryRepository registry = mock(WorkerRegistryRepository.class);
    private final WorkerRunProcesses processes = mock(WorkerRunProcesses.class);
    private final CatalogMirrorAccess mirror = mock(CatalogMirrorAccess.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final RunActivityRegistry activities = new RunActivityRegistry();
    private final Identity worker = new Identity("worker-0", UUID.randomUUID());
    private final UUID volumeId = UUID.randomUUID();
    private WorkerWorkspaceLease lease;
    private Path volume;
    private WorkerWorkspaceCleanupExecutor executor;
    private final OpenCodeSessionCleanup sessions = mock(OpenCodeSessionCleanup.class);

    @BeforeEach
    void prepare() throws Exception {
        volume = Files.createDirectory(temporary.resolve("volume")).toRealPath();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId());
        when(session.identity()).thenReturn(worker);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        when(registry.lockCurrentIncarnation(worker)).thenReturn(true);
        register(State.READY);
        when(processes.previousWritersGone()).thenReturn(true);
        when(processes.activities()).thenReturn(activities);
        when(processes.stopCleanupProcesses(any(), any())).thenReturn(true);
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        executor = new WorkerWorkspaceCleanupExecutor(queue, session, registry, lease, processes, mirror, volume,
                jdbc, transactions, sessions);
    }

    @AfterEach
    void close() throws Exception {
        if (lease != null) {
            lease.close();
        }
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void retriesSharedSessionsAfterRunRowAndFilesAreGone() throws Exception {
        var id = UUID.randomUUID();
        var job = pending(Kind.RUN, id.toString(), volume.resolve("runs").resolve(id.toString()));
        var file = write(job.path().resolve("payload"));
        String digest = "a".repeat(64);
        var marker = Files.createFile(job.path().resolve(".opencode-shared-" + digest + ".AGE.12"));
        when(processes.noRetentionWriters(id, job.path())).thenReturn(true);
        doThrow(new java.io.IOException("fixture")).doNothing()
                .when(sessions).clean(eq(job.path()), eq(digest), any());
        executor.poll();
        assertThat(marker).exists();
        assertThat(file).doesNotExist();
        verify(queue, never()).complete(job);
        verify(queue).recordError(eq(job), contains("IOException"));
        executor.poll();
        assertThat(job.path()).doesNotExist();
        verify(queue).complete(job);
        verify(sessions, times(2)).clean(eq(job.path()), eq(digest), any());
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void refusesSessionAndDirectoryDeletionWhenRunsDirectoryIsReplaced() throws Exception {
        var id = UUID.randomUUID();
        var runs = volume.resolve("runs");
        var moved = volume.resolve("old-runs");
        var job = pending(Kind.RUN, id.toString(), runs.resolve(id.toString()));
        String digest = "b".repeat(64);
        var marker = Files.createFile(Files.createDirectories(job.path()).resolve(".opencode-shared-" + digest));
        when(processes.noRetentionWriters(id, job.path())).thenReturn(true);
        doAnswer(call -> {
            var admitted = call.getArgument(2, BooleanSupplier.class);
            assertThat(admitted.getAsBoolean()).isTrue();
            Files.move(runs, moved);
            write(job.path().resolve("replacement"));
            assertThat(admitted.getAsBoolean()).isFalse();
            return null;
        }).when(sessions).clean(eq(job.path()), eq(digest), any());

        executor.poll();

        assertThat(moved.resolve(runs.relativize(marker))).exists();
        assertThat(job.path().resolve("replacement")).hasContent("keep");
        verify(queue, never()).complete(job);
        verify(queue).recordError(eq(job), contains("IOException"));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void rejectsForgedMarkerLinkWithoutAnySessionDeletion() throws Exception {
        var id = UUID.randomUUID();
        var job = pending(Kind.RUN, id.toString(), volume.resolve("runs").resolve(id.toString()));
        var outside = write(temporary.resolve("outside"));
        var marker = Files.createDirectories(job.path()).resolve(".opencode-shared-" + "0".repeat(64));
        Files.createSymbolicLink(marker, outside);
        executor.poll();
        assertThat(outside).hasContent("keep");
        assertThat(marker).isSymbolicLink();
        verify(queue, never()).complete(job);
        org.mockito.Mockito.verifyNoInteractions(sessions);
    }

    @Test
    void replacesTheScheduledPassAfterRegistrationSucceeds() {
        var scheduler = mock(TaskScheduler.class);
        var callback = new AtomicReference<Runnable>();
        var cron = new AtomicReference<>(WorkspaceRetentionSettings.DAILY_CLEANUP_CRON);
        var original = mock(ScheduledFuture.class);
        var replacement = mock(ScheduledFuture.class);
        var retention = mock(Runnable.class);
        when(scheduler.schedule(any(Runnable.class), any(Trigger.class)))
                .thenAnswer(call -> {
                    callback.set(call.getArgument(0));
                    return original;
                })
                .thenThrow(new RejectedExecutionException())
                .thenAnswer(call -> {
                    callback.set(call.getArgument(0));
                    assertThat(call.getArgument(1, CronTrigger.class).getExpression()).isEqualTo(cron.get());
                    return replacement;
                });
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(WorkerWorkspaceCleanupJob.class,
                    () -> new WorkerWorkspaceCleanupJob(session::identity, executor::poll, retention));
            context.registerBean(WorkerWorkspaceCleanupSchedule.class, () -> new WorkerWorkspaceCleanupSchedule(
                    cron::get, scheduler, context.getBean(WorkerWorkspaceCleanupJob.class)::scheduled));
            context.refresh();
            var schedule = context.getBean(WorkerWorkspaceCleanupSchedule.class);
            assertThat(schedule.effectiveSchedule()).isEqualTo(WorkspaceRetentionSettings.DAILY_CLEANUP_CRON);
            var obsoleteCallback = callback.get();

            cron.set("0 30 3 * * *");
            assertThat(schedule.reschedule()).isFalse();
            assertThat(schedule.effectiveSchedule()).isEqualTo(WorkspaceRetentionSettings.DAILY_CLEANUP_CRON);
            verify(original, never()).cancel(false);

            assertThat(schedule.reschedule()).isTrue();
            assertThat(schedule.effectiveSchedule()).isEqualTo(cron.get());
            verify(original).cancel(false);
            obsoleteCallback.run();
            callback.get().run();
            verify(queue, timeout(3000).times(1)).pending(worker.workerId(), null, 32);
            verify(retention, timeout(3000).times(1)).run();
        }
        verify(replacement).cancel(false);
    }

    @Test
    void onePassReadsAllPagesAndLeavesRejectedJobsForTheNextPass() {
        var jobs = IntStream.range(0, 33).mapToObj(index -> {
            var run = UUID.randomUUID();
            return new Job(worker.workerId(), Kind.RUN, run.toString(), volume.resolve(run.toString()));
        }).toList();
        when(queue.pending(worker.workerId(), null, 32)).thenReturn(jobs.subList(0, 32));
        when(queue.pending(worker.workerId(), jobs.get(31), 32)).thenReturn(List.of(jobs.getLast()));

        executor.poll();

        verify(queue).pending(worker.workerId(), null, 32);
        verify(queue).pending(worker.workerId(), jobs.get(31), 32);
        for (Job job : jobs) {
            verify(queue).recordError(eq(job), contains("canonical target"));
        }
        verify(queue, never()).complete(any());
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void abortedAcknowledgeRetriesOnVerifiedMountWithoutDeletingNeighbors() throws Exception {
        register(State.DRAINING);
        var run = UUID.randomUUID();
        var job = pending(Kind.RUN, run.toString(), volume.resolve("runs").resolve(run.toString()));
        write(job.path().resolve("result.txt"));
        var sibling = write(job.path().resolveSibling(UUID.randomUUID().toString()).resolve("result.txt"));
        var otherWorker = Files.createDirectory(temporary.resolve("other-volume"));
        var neighbor = write(otherWorker.resolve("runs").resolve(run.toString()).resolve("result.txt"));
        doThrow(new DataAccessResourceFailureException("lost acknowledgement")).doNothing().when(queue).complete(job);

        executor.poll();
        assertThat(job.path()).doesNotExist();
        verify(queue).recordError(eq(job), contains("DataAccessResourceFailureException"));

        executor.poll();
        verify(queue, times(2)).complete(job);
        assertThat(sibling).hasContent("keep");
        assertThat(neighbor).hasContent("keep");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void keepsCurrentTargetWhileWriterIsAdmittedAndForbidsNewWritersDuringCleanup() throws Exception {
        var run = UUID.randomUUID();
        var job = pending(Kind.RUN, run.toString(), volume.resolve("runs").resolve(run.toString()));
        var target = write(job.path().resolve("workspace.txt"));
        when(processes.stopCleanupProcesses(eq(run), any())).thenAnswer(call -> {
            assertThatThrownBy(() -> activities.enterWriter(run))
                    .isInstanceOf(RunActivityRegistry.RunStoppingException.class);
            return true;
        });
        try (var writer = activities.enterWriter(run)) {
            executor.poll();
            verify(queue).recordError(eq(job), contains("admitted writers"));
            verify(processes, never()).stopCleanupProcesses(any(), any());
            assertThat(target).exists();
        }

        executor.poll();
        verify(queue).complete(job);
        assertThat(target).doesNotExist();
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void retriesAnUnconfirmedNativeStopUnderTheSameTargetPermit() throws Exception {
        var run = UUID.randomUUID();
        var launch = UUID.randomUUID();
        var job = pending(Kind.RUN, run.toString(), volume.resolve("runs").resolve(run.toString()));
        var target = write(job.path().resolve("workspace.txt"));
        when(processes.stopCleanupProcesses(eq(run), any())).thenAnswer(call -> {
            activities.holdForUnconfirmedProcess(run, launch);
            return false;
        }).thenAnswer(call -> {
            activities.confirmProcessExit(run, launch);
            return true;
        });

        executor.poll();
        verify(queue).recordError(eq(job), contains("process exit"));
        assertThat(target).exists();

        executor.poll();
        verify(queue).complete(job);
        assertThat(target).doesNotExist();
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void removesOneSealedBenchmarkCaseAndOnlyRemovesAnEmptyParent() throws Exception {
        var benchmark = UUID.randomUUID();
        var firstCase = UUID.randomUUID();
        var secondCase = UUID.randomUUID();
        var root = volume.resolve("benchmark-evidence").resolve(benchmark.toString());
        var first = pending(Kind.BENCHMARK_EVIDENCE, benchmark + "/" + firstCase + "/1", root.resolve("case-1"));
        var second = new Job(worker.workerId(), Kind.BENCHMARK_EVIDENCE, benchmark + "/" + secondCase + "/2",
                root.resolve("case-2"));
        var nested = write(first.path().resolve("alias").resolve("metadata.json")).getParent();
        Files.setPosixFilePermissions(nested, PosixFilePermissions.fromString("r-xr-xr-x"));
        Files.setPosixFilePermissions(first.path(), PosixFilePermissions.fromString("r-xr-xr-x"));
        var survivor = write(second.path().resolve("result.json"));
        try (var adjacentWriter = activities.enterWriter(secondCase)) {
            executor.poll();
            verify(processes).stopCleanupProcesses(eq(firstCase), any());
            verify(queue).complete(first);
            assertThat(first.path()).doesNotExist();
            assertThat(survivor).hasContent("keep");
        }

        pending(second);
        executor.poll();
        verify(queue).complete(second);
        assertThat(root).doesNotExist();
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void refusesSymlinkAtTargetAndNeverFollowsNestedLinks() throws Exception {
        var run = UUID.randomUUID();
        var job = pending(Kind.RUN, run.toString(), volume.resolve("runs").resolve(run.toString()));
        var neighbor = write(temporary.resolve("neighbor").resolve("shared.txt"));
        Files.createDirectory(job.path().getParent());
        Files.createSymbolicLink(job.path(), neighbor.getParent());

        executor.poll();
        verify(queue, never()).complete(job);
        verify(queue).recordError(eq(job), contains("IOException"));
        assertThat(neighbor).hasContent("keep");

        Files.delete(job.path());
        Files.createDirectory(job.path());
        Files.createSymbolicLink(job.path().resolve("neighbor"), neighbor.getParent());
        executor.poll();
        verify(queue).complete(job);
        assertThat(job.path()).doesNotExist();
        assertThat(neighbor).hasContent("keep");
    }

    @Test
    void lostMountCannotDeleteOrConfirmAlreadyAbsentTarget() throws Exception {
        var run = UUID.randomUUID();
        var job = pending(Kind.RUN, run.toString(), volume.resolve("runs").resolve(run.toString()));
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), UUID.randomUUID().toString());

        executor.poll();
        verify(queue).recordError(eq(job), contains("mount"));
        verify(queue, never()).complete(job);
        verify(processes, never()).stopCleanupProcesses(any(), any());
    }

    @Test
    void invalidOwnerPathOrLiveSourceNeverAuthorizesDeletion() throws Exception {
        var run = UUID.randomUUID();
        var target = write(volume.resolve("runs").resolve(run.toString()).resolve("present.txt"));
        var legacyTarget = write(volume.resolve(run.toString()).resolve("present.txt"));
        var foreign = new Job("worker-1", Kind.RUN, run.toString(), target.getParent());
        var wrongPath = new Job(worker.workerId(), Kind.RUN, run.toString(), legacyTarget.getParent());
        var liveSource = pending(Kind.RUN, run.toString(), target.getParent());
        when(queue.pending(eq(worker.workerId()), eq(null), anyInt())).thenReturn(List.of(foreign, wrongPath, liveSource));
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(run))).thenReturn(true);

        executor.poll();
        verify(queue, never()).recordError(eq(foreign), anyString());
        verify(queue).recordError(eq(wrongPath), contains("canonical target"));
        verify(queue).recordError(eq(liveSource), contains("still active"));
        verify(queue, never()).complete(any());
        assertThat(target).hasContent("keep");
        assertThat(legacyTarget).hasContent("keep");
    }

    @Test
    void assistantCleanupKeepsTheCurrentIncarnationFence() throws Exception {
        var id = UUID.randomUUID();
        var path = volume.resolve("assistant").resolve(id.toString());
        var job = new Job(worker.workerId(), Kind.ASSISTANT_CONVERSATION, id.toString(), path);
        var target = write(path.resolve("chat.json"));
        when(queue.pending(eq(worker.workerId()), eq(null), anyInt()))
                .thenReturn(List.of(job));
        when(registry.lockCurrentIncarnation(worker)).thenReturn(false);

        executor.poll();

        verify(registry).lockCurrentIncarnation(worker);
        verify(processes, never()).stopCleanupProcesses(any(), any());
        verify(queue, never()).complete(any());
        assertThat(target).hasContent("keep");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void stopsOnlyConversationActivityEvenWhenRunHasSameUuid() throws Exception {
        var id = UUID.randomUUID();
        var job = pending(Kind.ASSISTANT_CONVERSATION, id.toString(), volume.resolve("assistant").resolve(id.toString()));
        var conversation = write(job.path().resolve("chat.json"));
        var run = write(volume.resolve("runs").resolve(id.toString()).resolve("run-log.json"));

        try (var runWriter = activities.enterWriter(id)) {
            executor.poll();
        }

        verify(processes).stopCleanupProcesses(eq(AssistantAcpSessionStore.conversationActivityId(id)), any());
        verify(processes, never()).stopCleanupProcesses(eq(id), any());
        verify(queue).complete(job);
        assertThat(conversation).doesNotExist();
        assertThat(run).hasContent("keep");
    }

    @Test
    void doesNotTouchNewMirrorIfSelectedJobNoLongerExists() throws Exception {
        var job = pending(Kind.CATALOG_MIRROR, "abcd1234", volume.resolve(".catalog-repo").resolve("abcd1234"));
        var contents = write(job.path().resolve("HEAD"));
        var lock = mock(CatalogMirrorAccess.Lease.class);
        when(mirror.tryAcquireCleanup(worker, job.path())).thenReturn(Optional.of(lock));
        when(queue.find(job)).thenReturn(Optional.empty());

        executor.poll();
        verify(lock).close();
        verify(queue, never()).complete(any());
        assertThat(contents).hasContent("keep");
    }

    private void register(State state) {
        var registration = new Registration(worker, URI.create("http://localhost:8080"), volume.toString(), "default", 1);
        when(registry.findByWorkerId(worker.workerId())).thenReturn(Optional.of(
                new Entry(registration, state, Instant.now(), 1, false, false, null)));
    }

    private Job pending(Kind kind, String key, Path path) {
        var job = new Job(worker.workerId(), kind, key, path);
        pending(job);
        return job;
    }

    private void pending(Job job) {
        when(queue.pending(eq(worker.workerId()), eq(null), anyInt())).thenReturn(List.of(job));
        when(queue.find(job)).thenReturn(Optional.of(job));
    }

    private Path write(Path path) throws Exception {
        Files.createDirectories(path.getParent());
        return Files.writeString(path, "keep");
    }
}
