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
