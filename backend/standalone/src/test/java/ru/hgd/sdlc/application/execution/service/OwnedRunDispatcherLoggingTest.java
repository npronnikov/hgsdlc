package ru.hgd.sdlc.application.execution.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun.Stage;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DueRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OwnedRunDispatcherLoggingTest {
    private final Logger logger = (Logger) LoggerFactory.getLogger(OwnedRunDispatcher.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Identity worker = new Identity("worker-0", UUID.randomUUID());
    private final UUID runId = UUID.randomUUID();
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private Level previousLevel;

    @BeforeEach
    void captureLogs() {
        previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void releaseLogs() {
        logger.detachAppender(appender);
        appender.stop();
        logger.setLevel(previousLevel);
    }

    @ParameterizedTest
    @EnumSource(value = Stage.class, names = {"CREATED", "QUEUED"})
    void workerTickLogsFailureFromCurrentStage(Stage stage) {
        var dispatcher = dispatcher(stage, Runnable::run, run -> { throw new RuntimeException("boom"); });

        assertDoesNotThrow(() -> dispatcher.wake(runId));

        assertTrue(appender.list.stream().anyMatch(event -> event.getLevel() == Level.WARN
                && event.getFormattedMessage().equals("Worker tick failed for run " + runId)
                && event.getThrowableProxy() != null));
    }

    @Test
    void rejectedExecutorWakeLogsRunAndWorkerWithoutExceptionDetails() {
        String secret = "https://alice:super-secret@example.com/repo.git /Users/alice/private/repo";
        var dispatcher = dispatcher(Stage.QUEUED, task -> { throw new RejectedExecutionException(secret); },
                run -> { throw new AssertionError("Rejected work must not advance"); });

        assertDoesNotThrow(() -> dispatcher.wake(runId));

        var rejection = appender.list.stream()
                .filter(event -> event.getFormattedMessage().equals("Worker executor rejected run " + runId + " on " + worker.workerId()))
                .findFirst().orElseThrow();
        assertFalse(rejection.getFormattedMessage().contains("super-secret"));
        assertFalse(rejection.getFormattedMessage().contains("/Users/alice"));
        assertNull(rejection.getThrowableProxy());
    }

    private OwnedRunDispatcher dispatcher(Stage stage, Executor executor, Function<DispatchableRun, Outcome> advance) {
        var work = new DispatchableRun(new RunWork(runId, worker.workerId(), worker.incarnationId(), 1,
                "start", UUID.randomUUID()), stage);
        when(queue.findDispatchable(worker, runId)).thenReturn(Optional.of(work));
        when(queue.findDueOwned(eq(worker.workerId()), isNull(), anyInt()))
                .thenReturn(List.of(new DueRun(runId, Instant.now(), 1)));
        return new OwnedRunDispatcher(worker, queue, () -> true, executor, advance,
                ignored -> {}, new RunActivityRegistry(), null, () -> null, Runnable::run, () -> 1);
    }
}
