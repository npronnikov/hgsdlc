package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.command.SubmitGateReviewDecisionCommand;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;

class GateReviewConcurrencyTest extends GateReviewDecisionTestBase {
    @org.springframework.beans.factory.annotation.Autowired RunLifecycleService lifecycle;
    @org.springframework.beans.factory.annotation.Autowired ru.hgd.sdlc.application.execution.support.RunWorkflowLockService workflowLocks;
    @org.springframework.beans.factory.annotation.Autowired org.springframework.transaction.PlatformTransactionManager manager;
    @org.springframework.boot.test.mock.mockito.SpyBean ru.hgd.sdlc.application.execution.support.GateReviewPolicyService policy;
    @org.springframework.boot.test.mock.mockito.SpyBean ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository guardedGates;

    @Test
    void twoQaVerdictsAtSameVersionHaveOneOwnerOneReceiptAndOneConflict() throws Exception {
        start(GateReviewVerdict.APPROVE);
        var qa1 = actor(TeamRole.QA);
        var qa2 = actor(TeamRole.QA);
        var results = race(
                () -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), qa1),
                () -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), qa2));
        assertEquals(1, results.stream().filter(ConflictException.class::isInstance).count());
        var slot = slots.findByCycleId(savedCycle().getId()).stream().filter(s -> s.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        assertTrue(List.of(qa1.getId(), qa2.getId()).contains(slot.getReviewerUserId()));
        assertEquals(1, savedCycle().getResourceVersion());
        assertEquals(2, receiptCount());
    }

    @Test
    void lastTwoVerdictsWithSameCycleVersionConflictThenRefreshedExplicitRetryCompletes() throws Exception {
        start(GateReviewVerdict.APPROVE);
        var qa = actor(TeamRole.QA);
        var sa = actor(TeamRole.SA);
        var results = race(
                () -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), qa),
                () -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.SA, GateReviewVerdict.REWORK), sa));
        assertEquals(1, results.stream().filter(ConflictException.class::isInstance).count());
        assertEquals(GateReviewCycleStatus.IN_PROGRESS, savedCycle().getStatus());
        assertEquals(1, savedCycle().getResourceVersion());
        var pending = slots.findByCycleId(savedCycle().getId()).stream().filter(s -> s.getStatus() == GateReviewSlotStatus.PENDING).findFirst().orElseThrow();
        reviews.reviewDecision(gate.getId(), decision(1, pending.getReviewerRole(), GateReviewVerdict.REWORK), pending.getReviewerRole() == TeamRole.QA ? qa : sa);
        assertEquals(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE, savedCycle().getStatus());
        assertEquals(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, savedGate().getStatus());
        assertEquals(3, receiptCount());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from audit_events where event_type = 'transition_applied'", Integer.class));
    }

    @Test
    void sameKeyDuplicateReturnsIdenticalAcknowledgmentWithoutSecondVersionIncrement() throws Exception {
        start(GateReviewVerdict.REWORK);
        var qa = actor(TeamRole.QA);
        var command = decision(0, TeamRole.QA, GateReviewVerdict.REWORK);
        var results = race(() -> reviews.reviewDecision(gate.getId(), command, qa), () -> reviews.reviewDecision(gate.getId(), command, qa));
        assertEquals(results.get(0), results.get(1));
        assertEquals(1, savedCycle().getResourceVersion());
        assertEquals(2, receiptCount());
    }

    @Test
    void workspaceClearingWaitsForAcceptedVerdictGateGuard() throws Exception {
        start(GateReviewVerdict.APPROVE);
        var guarded = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var clearingStarted = new CountDownLatch(1);
        var cleared = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.callRealMethod();
            guarded.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return null;
        }).when(policy).requireReviewerAction(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var verdict = executor.submit(() -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA)));
            assertTrue(guarded.await(10, TimeUnit.SECONDS));
            var cleanup = executor.submit(() -> workflowLocks.withLock(run.getId(), () -> {
                clearingStarted.countDown();
                runRepository.markCleared(run.getId(), java.time.Instant.now());
                cleared.countDown();
            }));
            assertTrue(clearingStarted.await(10, TimeUnit.SECONDS));
            try { assertFalse(cleared.await(250, TimeUnit.MILLISECONDS), "cleanup crossed the held reviewer gate guard"); }
            finally { release.countDown(); }
            verdict.get(20, TimeUnit.SECONDS);
            cleanup.get(20, TimeUnit.SECONDS);
            assertNotNull(runRepository.findById(run.getId()).orElseThrow().getClearedAt());
            assertEquals(1, savedCycle().getResourceVersion());
            assertEquals(2, receiptCount());
        } finally { release.countDown(); }
    }

    @Test
    void clearedOrCancelledRunRejectsNewVerdictWithoutOrphanReceipt() {
        start(GateReviewVerdict.APPROVE);
        workflowLocks.withLock(run.getId(), () -> runRepository.markCleared(run.getId(), java.time.Instant.now()));
        assertThrows(ConflictException.class, () -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA)));
        assertEquals(1, receiptCount());
        assertEquals(0, savedCycle().getResourceVersion());
        lifecycle.cancelRun(run.getId(), assignee);
        assertThrows(ConflictException.class, () -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.SA, GateReviewVerdict.REWORK), actor(TeamRole.SA)));
        assertEquals(1, receiptCount());
        assertTrue(slots.findByCycleId(savedCycle().getId()).stream().allMatch(slot -> slot.getStatus() == GateReviewSlotStatus.PENDING));
    }

    @Test
    void verdictAndCancelSerializeOnGateGuardWithoutDeadlockOrOrphans() throws Exception {
        start(GateReviewVerdict.APPROVE);
        var qa = actor(TeamRole.QA);
        var results = race(() -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), qa),
                () -> lifecycle.cancelRun(run.getId(), assignee));
        assertEquals(GateStatus.CANCELLED, savedGate().getStatus());
        assertEquals(RunStatus.CANCELLED, runRepository.findById(run.getId()).orElseThrow().getStatus());
        assertTrue(results.stream().noneMatch(value -> value instanceof RuntimeException && !(value instanceof ConflictException)), results.toString());
        long finalSlots = slots.findByCycleId(savedCycle().getId()).stream().filter(slot -> slot.getStatus() == GateReviewSlotStatus.APPROVED).count();
        assertEquals(1 + finalSlots, receiptCount());
    }

    static List<Object> race(Supplier<?> first, Supplier<?> second) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> run(ready, start, first));
            var two = executor.submit(() -> run(ready, start, second));
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            return List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS));
        }
    }
    private static Object run(CountDownLatch ready, CountDownLatch start, Supplier<?> operation) throws Exception {
        ready.countDown();
        assertTrue(start.await(10, TimeUnit.SECONDS));
        try { return operation.get(); } catch (RuntimeException ex) { return ex; }
    }
}
