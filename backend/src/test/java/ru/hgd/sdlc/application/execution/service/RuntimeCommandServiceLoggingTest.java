package ru.hgd.sdlc.application.execution.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.SyncTaskExecutor;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class RuntimeCommandServiceLoggingTest {

    @Test
    void dispatchStartRunLogsNormalizedFailure() {
        RunLifecycleService runLifecycleService = mock(RunLifecycleService.class);
        UUID runId = UUID.randomUUID();
        doThrow(new RuntimeException("boom")).when(runLifecycleService).startRun(runId);
        RuntimeCommandService service = new RuntimeCommandService(
                runLifecycleService,
                mock(RunStepService.class),
                mock(GateDecisionService.class),
                mock(RunPublishService.class),
                mock(GateAskService.class),
                mock(RunCleanupService.class),
                mock(RunWorkspaceCleanupService.class),
                new SyncTaskExecutor(),
                mock(ru.hgd.sdlc.application.authz.AuthorizationService.class),
                mock(RunCodeEditService.class)
        );
        ListAppender<ILoggingEvent> appender = attachAppender(RuntimeCommandService.class);

        service.dispatchStartRun(runId);

        assertTrue(appender.list.stream().anyMatch(event ->
                event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains("async_run_failed operation=start_run run_id=" + runId)
                        && event.getThrowableProxy() != null
        ));
    }

    @Test
    void dispatchProcessRunStepLogsNormalizedFailure() {
        RunStepService runStepService = mock(RunStepService.class);
        UUID runId = UUID.randomUUID();
        doThrow(new RuntimeException("boom")).when(runStepService).processRunStep(runId);
        RuntimeCommandService service = new RuntimeCommandService(
                mock(RunLifecycleService.class),
                runStepService,
                mock(GateDecisionService.class),
                mock(RunPublishService.class),
                mock(GateAskService.class),
                mock(RunCleanupService.class),
                mock(RunWorkspaceCleanupService.class),
                new SyncTaskExecutor(),
                mock(ru.hgd.sdlc.application.authz.AuthorizationService.class),
                mock(RunCodeEditService.class)
        );
        ListAppender<ILoggingEvent> appender = attachAppender(RuntimeCommandService.class);

        service.dispatchProcessRunStep(runId);

        assertTrue(appender.list.stream().anyMatch(event ->
                event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains("async_run_failed operation=process_run_step run_id=" + runId)
                        && event.getThrowableProxy() != null
        ));
    }

    @Test
    void dispatchProcessRunStepSwallowsRejectedSubmissionAndLogsSafeStructuredWarning() {
        UUID runId = UUID.randomUUID();
        String secret = "https://alice:super-secret@example.com/repo.git /Users/alice/private/repo";
        RuntimeCommandService service = new RuntimeCommandService(
                mock(RunLifecycleService.class),
                mock(RunStepService.class),
                mock(GateDecisionService.class),
                mock(RunPublishService.class),
                mock(GateAskService.class),
                mock(RunCleanupService.class),
                mock(RunWorkspaceCleanupService.class),
                task -> { throw new java.util.concurrent.RejectedExecutionException(secret); },
                mock(ru.hgd.sdlc.application.authz.AuthorizationService.class),
                mock(RunCodeEditService.class)
        );
        ListAppender<ILoggingEvent> appender = attachAppender(RuntimeCommandService.class);

        assertDoesNotThrow(() -> service.dispatchProcessRunStep(runId));

        ILoggingEvent rejection = appender.list.stream()
                .filter(event -> event.getFormattedMessage().contains("error_code=task_submission_rejected"))
                .findFirst()
                .orElseThrow();
        assertTrue(rejection.getFormattedMessage().contains("operation=process_run_step run_id=" + runId));
        assertFalse(rejection.getFormattedMessage().contains("super-secret"));
        assertFalse(rejection.getFormattedMessage().contains("/Users/alice"));
        assertTrue(rejection.getThrowableProxy() == null);
    }

    private ListAppender<ILoggingEvent> attachAppender(Class<?> type) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }
}
