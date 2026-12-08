package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AcpCompletionBarrierTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(String value) throws Exception { return mapper.readTree(value); }

    @Test
    void nestedChildrenAndReassignmentsBlockUntilLatestSuccessfulIdle() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3));
        barrier.update("foreign", json("""
                {"sessionUpdate":"subagent_update","sessionId":"intruder"}
                """));
        assertFalse(barrier.owns("intruder"));
        barrier.update("root", json("""
                {"sessionUpdate":"subagent_update","sessionId":"a","state":{"state":"running"}}
                """));
        barrier.update("a", json("""
                {"sessionUpdate":"subagent_update","sessionId":"b","state":{"state":"running"}}
                """));
        assertFalse(barrier.childrenComplete());
        barrier.update("root", json("""
                {"sessionUpdate":"subagent_update","sessionId":"a","state":{"state":"idle","stopReason":"end_turn"}}
                """));
        assertFalse(barrier.childrenComplete());
        barrier.update("a", json("""
                {"sessionUpdate":"subagent_update","sessionId":"b","state":{"state":"idle","stopReason":"end_turn"}}
                """));
        assertTrue(barrier.childrenComplete());
        assertTrue(barrier.takeFinalizationRequired());
        barrier.update("a", json("""
                {"sessionUpdate":"subagent_update","sessionId":"b","title":"renamed"}
                """));
        assertTrue(barrier.childrenComplete());
        barrier.update("a", json("""
                {"sessionUpdate":"subagent_update","sessionId":"b","state":null}
                """));
        assertFalse(barrier.childrenComplete());
        barrier.update("a", json("""
                {"sessionUpdate":"subagent_update","sessionId":"b","state":{"state":"idle","stopReason":"error"}}
                """));
        assertEquals("ACP_COMPLETION_CHILD_FAILED", assertThrows(AcpRuntimeException.class, barrier::childrenComplete).getErrorCode());
    }

    @Test
    void completedTaskStillWaitsForParentNotificationTurn() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3));
        barrier.baseline(json(""" 
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        var completed = json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"a","kind":"agent","status":"completed","isBackgrounded":true,"startTime":1}]}
                """);
        assertFalse(barrier.tasksComplete(completed));
        barrier.update("root", json("""
                {"_meta":{"source":"background_notification","backgroundTask":{"taskId":"a"}}}
                """));
        assertFalse(barrier.tasksComplete(completed));
        barrier.notificationEnd(json("""
                {"sessionId":"root","source":"background_notification","reason":"end_turn"}
                """));
        assertTrue(barrier.tasksComplete(completed));
        assertThrows(AcpRuntimeException.class, () -> barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root"}
                """)));
    }

    @Test
    void settledForegroundTaskMayUnregisterButVanishedRunningTaskFails() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3));
        barrier.baseline(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        assertFalse(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"fg","kind":"agent","status":"running","isBackgrounded":false,"startTime":1}]}
                """)));
        assertTrue(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"fg","kind":"agent","status":"completed","isBackgrounded":false,"startTime":1,"endTime":2}]}
                """)));
        // Qwen unregisters the finished foreground task; its disappearance is legal
        assertTrue(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """)));
        // a task observed mid-flight that vanishes without a confirmed completion is lost work
        assertFalse(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"x","kind":"agent","status":"running","isBackgrounded":true,"startTime":1}]}
                """)));
        assertEquals("ACP_COMPLETION_OBSERVATION_LOST",
                assertThrows(AcpRuntimeException.class, () -> barrier.tasksComplete(json("""
                        {"v":1,"sessionId":"root","tasks":[]}
                        """))).getErrorCode());
    }

    @Test
    void failedBackgroundTaskWaitsForTheParentAndDoesNotFailTheAttempt() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3));
        barrier.baseline(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        // The agent stopped its own background poller: the helper failed, the task itself is done
        var failed = json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"bg_poll","kind":"shell","status":"failed","isBackgrounded":true,"startTime":1,"endTime":2}]}
                """);
        assertFalse(barrier.tasksComplete(failed));
        barrier.update("root", json("""
                {"_meta":{"source":"background_notification","backgroundTask":{"taskId":"bg_poll"}}}
                """));
        assertFalse(barrier.tasksComplete(failed));
        barrier.notificationEnd(json("""
                {"sessionId":"root","source":"background_notification","reason":"end_turn"}
                """));
        assertTrue(barrier.tasksComplete(failed));
        // the failed helper may be unregistered from the registry once it is settled
        assertTrue(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """)));
    }

    @Test
    void failedBackgroundTaskSettlesAfterGraceWhenNoNotificationEverComes() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3), 60);
        barrier.baseline(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        var killed = json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"bg_poll","kind":"shell","status":"cancelled","isBackgrounded":true,"startTime":1,"endTime":2}]}
                """);
        assertFalse(barrier.tasksComplete(killed));
        Thread.sleep(100);
        assertTrue(barrier.tasksComplete(killed));
    }

    @Test
    void failedHelperWithoutResultProcessingSettlesImmediately() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3), 60_000);
        barrier.baseline(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        // foreground subagent: its result is consumed inline by the parent
        assertTrue(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"fg","kind":"agent","status":"failed","isBackgrounded":false,"startTime":1,"endTime":2}]}
                """)));
        // owned by a child session: confirmed by that child's own completion
        assertTrue(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[
                    {"id":"fg","kind":"agent","status":"failed","isBackgrounded":false,"startTime":1,"endTime":2},
                    {"id":"bg","kind":"shell","status":"cancelled","isBackgrounded":true,"startTime":1,"endTime":2,"ownerAgentId":"child-1"}]}
                """)));
    }

    @Test
    void shellAndMonitorRegistryEntriesAreBackgroundWork() throws Exception {
        // Qwen 0.21.1 carries isBackgrounded only on agent-kind entries: shell and monitor
        // entries without the field are background work whose result needs a notification
        // turn — a missing field must not read as "foreground"
        var shell = new AcpCompletionBarrier("root", Duration.ofSeconds(3), 60_000);
        shell.baseline(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        assertFalse(shell.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"sh","kind":"shell","status":"completed","startTime":1,"endTime":2}]}
                """)));
        shell.update("root", json("""
                {"_meta":{"source":"background_notification","backgroundTask":{"taskId":"sh"}}}
                """));
        shell.notificationEnd(json("""
                {"sessionId":"root","source":"background_notification","reason":"end_turn"}
                """));
        assertTrue(shell.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"sh","kind":"shell","status":"completed","startTime":1,"endTime":2}]}
                """)));

        var monitor = new AcpCompletionBarrier("root", Duration.ofSeconds(3), 60_000);
        monitor.baseline(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        assertFalse(monitor.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"m","kind":"monitor","status":"failed","startTime":1,"endTime":2}]}
                """)));
    }

    @Test
    void relaunchedRunningTaskVanishingFailsObservationLost() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3), 60_000);
        barrier.baseline(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        assertFalse(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"p","kind":"shell","status":"failed","startTime":1,"endTime":10}]}
                """)));
        // the same id relaunched and observed running
        assertFalse(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"p","kind":"shell","status":"running","startTime":20}]}
                """)));
        // the relaunched launch vanished mid-flight: the settled state of the previous
        // launch must not mask the loss
        assertEquals("ACP_COMPLETION_OBSERVATION_LOST",
                assertThrows(AcpRuntimeException.class, () -> barrier.tasksComplete(json("""
                        {"v":1,"sessionId":"root","tasks":[]}
                        """))).getErrorCode());
    }

    @Test
    void consumedFailedResultProducesNoWarningWhenUnregistered() throws Exception {
        ch.qos.logback.classic.Logger barrierLog = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(AcpCompletionBarrier.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        barrierLog.addAppender(appender);
        try {
            var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3));
            barrier.baseline(json("""
                    {"v":1,"sessionId":"root","tasks":[]}
                    """));
            var failed = json("""
                    {"v":1,"sessionId":"root","tasks":[{"id":"bg_poll","kind":"shell","status":"failed","startTime":1,"endTime":2}]}
                    """);
            assertFalse(barrier.tasksComplete(failed));
            barrier.update("root", json("""
                    {"_meta":{"source":"background_notification","backgroundTask":{"taskId":"bg_poll"}}}
                    """));
            barrier.notificationEnd(json("""
                    {"sessionId":"root","source":"background_notification","reason":"end_turn"}
                    """));
            assertTrue(barrier.tasksComplete(failed));
            assertTrue(barrier.tasksComplete(json("""
                    {"v":1,"sessionId":"root","tasks":[]}
                    """)));
            assertTrue(appender.list.stream()
                            .noneMatch(event -> event.getLevel() == ch.qos.logback.classic.Level.WARN),
                    () -> "no warning expected for a consumed result: " + appender.list);
        } finally {
            barrierLog.detachAppender(appender);
        }
    }

    @Test
    void relaunchedTaskFailureGetsAFreshGraceWindow() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3), 200);
        barrier.baseline(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        var first = json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"p","kind":"shell","status":"failed","startTime":1,"endTime":10}]}
                """);
        var relaunched = json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"p","kind":"shell","status":"failed","startTime":20,"endTime":30}]}
                """);
        assertFalse(barrier.tasksComplete(first));
        Thread.sleep(250);
        assertTrue(barrier.tasksComplete(first));
        // the same task id relaunched and failed again (a new endTime): the grace window
        // restarts instead of settling instantly on the first failure's expired stamp
        assertFalse(barrier.tasksComplete(relaunched));
        Thread.sleep(250);
        assertTrue(barrier.tasksComplete(relaunched));
        // a bridge that omits endTime on killed tasks: the relaunch identity falls back to
        // startTime, so the restarted window works without endTime too
        var noEndFirst = json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"q","kind":"shell","status":"failed","startTime":1}]}
                """);
        var noEndRelaunched = json("""
                {"v":1,"sessionId":"root","tasks":[{"id":"q","kind":"shell","status":"failed","startTime":50}]}
                """);
        assertFalse(barrier.tasksComplete(noEndFirst));
        Thread.sleep(250);
        assertTrue(barrier.tasksComplete(noEndFirst));
        assertFalse(barrier.tasksComplete(noEndRelaunched));
        Thread.sleep(250);
        assertTrue(barrier.tasksComplete(noEndRelaunched));
    }

    @Test
    void childOwnedMonitorCompletionNeedsNoRootNotification() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofSeconds(3));
        barrier.baseline(json("""
                {"v":1,"sessionId":"root","tasks":[]}
                """));
        // Qwen routes the monitor's result notification to the owning child session;
        // the root never observes it, so the terminal status itself must complete the wait
        assertTrue(barrier.tasksComplete(json("""
                {"v":1,"sessionId":"root","tasks":[
                    {"id":"bg","kind":"monitor","status":"completed","isBackgrounded":true,
                     "startTime":1,"endTime":2,"ownerAgentId":"child-1"}]}
                """)));
    }

    @Test
    void abortWakesWaitAndDeadlineIsNotRenewed() throws Exception {
        var barrier = new AcpCompletionBarrier("root", Duration.ofMillis(40));
        Thread.sleep(60);
        assertEquals("ACP_COMPLETION_TIMEOUT", assertThrows(AcpRuntimeException.class, barrier::remaining).getErrorCode());
        var active = new AcpCompletionBarrier("root", Duration.ofSeconds(10));
        var waiting = CompletableFuture.runAsync(() -> { while (true) active.awaitChange(); });
        active.fail(AcpCompletionBarrier.error("CANCELLED", "cancelled"));
        assertThrows(java.util.concurrent.ExecutionException.class, () -> waiting.get(1, TimeUnit.SECONDS));
    }
}
