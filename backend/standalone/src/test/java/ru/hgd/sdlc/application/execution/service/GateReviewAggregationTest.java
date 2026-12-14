package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.mock.mockito.MockBean;
import ru.hgd.sdlc.application.execution.command.SubmitGateReviewDecisionCommand;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GateReviewAggregationTest extends GateReviewDecisionTestBase {
    // Aggregation commits real H2 state/receipts, then hands off to external finalization.
    // Real Git, transition, recovery and replay remain covered by GateReviewFinalizationTest.
    @MockBean GateReviewFinalizationService finalizer;

    @Test
    void intermediateVerdictClaimsWithoutCommentAdvancesCycleAndReplaysOriginalFlushedAcknowledgment() {
        start(GateReviewVerdict.APPROVE);
        var qa = actor(TeamRole.QA);
        var command = decision(0, TeamRole.QA, GateReviewVerdict.APPROVE);
        var response = reviews.reviewDecision(gate.getId(), command, qa);
        assertEquals(1, response.cycle().version());
        assertEquals(1, savedCycle().getResourceVersion());
        assertEquals(GateReviewCycleStatus.IN_PROGRESS, response.cycle().status());
        assertEquals(GateStatus.REVIEW_IN_PROGRESS, response.phase());
        var slot = response.slots().stream().filter(s -> s.reviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        assertEquals(qa.getId(), slot.reviewerUserId());
        assertEquals(GateReviewSlotStatus.APPROVED, slot.status());
        assertNotNull(slot.claimedAt());
        assertNotNull(slot.decidedAt());
        assertNull(slot.decisionComment());
        assertEquals(1, slot.version());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from gate_review_comments", Integer.class));
        reviews.reviewDecision(gate.getId(), decision(1, TeamRole.SA, GateReviewVerdict.REWORK), actor(TeamRole.SA));
        assertEquals(response, reviews.reviewDecision(gate.getId(), command, qa));
        assertEquals(3, receiptCount());
        assertEquals(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, savedGate().getStatus());
        assertThrows(ConflictException.class, () -> reviews.reviewDecision(gate.getId(),
                new SubmitGateReviewDecisionCommand(1L, TeamRole.QA, GateReviewVerdict.APPROVE, null, command.clientRequestId()), qa));
    }

    @ParameterizedTest
    @CsvSource({"APPROVE, APPROVE, APPROVE, COMPLETED_UNANIMOUS", "REWORK, REWORK, REWORK, COMPLETED_UNANIMOUS",
            "APPROVE, REWORK, REWORK, RETURNED_TO_ASSIGNEE", "REWORK, APPROVE, APPROVE, RETURNED_TO_ASSIGNEE",
            "APPROVE, APPROVE, REWORK, RETURNED_TO_ASSIGNEE", "REWORK, REWORK, APPROVE, RETURNED_TO_ASSIGNEE",
            "APPROVE, REWORK, APPROVE, RETURNED_TO_ASSIGNEE", "REWORK, APPROVE, REWORK, RETURNED_TO_ASSIGNEE"})
    void waitsForEverySlotBeforeComparingAllVerdicts(GateReviewVerdict initial, GateReviewVerdict first,
            GateReviewVerdict last, GateReviewCycleStatus expected) {
        start(initial);
        var partial = reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, first), actor(TeamRole.QA));
        assertEquals(GateReviewCycleStatus.IN_PROGRESS, partial.cycle().status());
        assertEquals(GateStatus.REVIEW_IN_PROGRESS, savedGate().getStatus());
        assertNull(savedGate().getClosedAt());
        verifyNoInteractions(finalizer);
        var result = reviews.reviewDecision(gate.getId(), decision(partial.cycle().version(), TeamRole.SA, last), actor(TeamRole.SA));
        assertEquals(expected, result.cycle().status());
        assertNotNull(result.cycle().completedAt());
        assertTrue(result.cycle().version() > partial.cycle().version());
        assertEquals(expected, savedCycle().getStatus());
        assertEquals(3, receiptCount());
        if (expected == GateReviewCycleStatus.RETURNED_TO_ASSIGNEE) {
            verifyNoInteractions(finalizer);
            assertEquals(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, savedGate().getStatus());
            assertNull(savedGate().getClosedAt());
        } else {
            verify(finalizer).tryFinalize(result.cycle().id());
            verifyNoMoreInteractions(finalizer);
            assertEquals(GateStatus.REVIEW_IN_PROGRESS, savedGate().getStatus());
            assertNull(savedGate().getClosedAt());
        }
    }

    @Test
    void immutableVerdictAndUuidOwnershipRejectNewMutationWithoutReceipt() {
        start(GateReviewVerdict.APPROVE);
        var qa = actor(TeamRole.QA);
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), qa);
        assertThrows(ConflictException.class, () -> reviews.reviewDecision(gate.getId(), decision(1, TeamRole.QA, GateReviewVerdict.REWORK), qa));
        var sameLogin = actor(TeamRole.QA);
        sameLogin.setUsername(qa.getUsername());
        assertThrows(ForbiddenException.class, () -> reviews.reviewDecision(gate.getId(), decision(1, TeamRole.QA, GateReviewVerdict.APPROVE), sameLogin));
        assertEquals(2, receiptCount());
        assertEquals(GateReviewSlotStatus.APPROVED, slots.findByCycleId(savedCycle().getId()).stream()
                .filter(s -> s.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow().getStatus());
    }

    @Test
    void wrongRoleDisabledForeignAndOperatorActorsCannotClaimReviewerSlot() {
        start(GateReviewVerdict.APPROVE);
        var command = decision(0, TeamRole.QA, GateReviewVerdict.REWORK);
        assertThrows(ForbiddenException.class, () -> reviews.reviewDecision(gate.getId(), command, actor(TeamRole.DEV)));
        var disabled = actor(TeamRole.QA);
        disabled.setEnabled(false);
        assertThrows(ForbiddenException.class, () -> reviews.reviewDecision(gate.getId(), command, disabled));
        var foreign = actor(TeamRole.QA);
        foreign.setTeamId(createTeam("another-review-team").getId());
        assertThrows(ForbiddenException.class, () -> reviews.reviewDecision(gate.getId(), command, foreign));
        var operator = ru.hgd.sdlc.domain.auth.User.builder().id(UUID.randomUUID()).username("operator")
                .enabled(true).globalRole(ru.hgd.sdlc.domain.auth.GlobalRole.ADMIN).build();
        assertThrows(ForbiddenException.class, () -> reviews.reviewDecision(gate.getId(), command, operator));
        assertEquals(1, receiptCount());
        assertEquals(0, savedCycle().getResourceVersion());
    }

    @Test
    void malformedReviewerCommandHasNoClaimOrReceiptAndMissingGateIsNotFound() {
        start(GateReviewVerdict.REWORK);
        var qa = actor(TeamRole.QA);
        assertThrows(ValidationException.class, () -> reviews.reviewDecision(gate.getId(), null, qa));
        for (var command : java.util.List.of(
                new SubmitGateReviewDecisionCommand(null, TeamRole.QA, GateReviewVerdict.APPROVE, null, UUID.randomUUID()),
                new SubmitGateReviewDecisionCommand(-1L, TeamRole.QA, GateReviewVerdict.APPROVE, null, UUID.randomUUID()),
                new SubmitGateReviewDecisionCommand(0L, null, GateReviewVerdict.APPROVE, null, UUID.randomUUID()),
                new SubmitGateReviewDecisionCommand(0L, TeamRole.QA, null, null, UUID.randomUUID()),
                new SubmitGateReviewDecisionCommand(0L, TeamRole.QA, GateReviewVerdict.APPROVE, null, null))) {
            assertThrows(ValidationException.class, () -> reviews.reviewDecision(gate.getId(), command, qa));
        }
        assertThrows(NotFoundException.class, () -> reviews.reviewDecision(UUID.randomUUID(), decision(0, TeamRole.QA, GateReviewVerdict.REWORK), qa));
        assertEquals(1, receiptCount());
        assertEquals(0, savedCycle().getResourceVersion());
    }

    @Test
    void staleCycleVersionCannotWriteOtherSlot() {
        start(GateReviewVerdict.APPROVE);
        reviews.reviewDecision(gate.getId(), decision(0, TeamRole.QA, GateReviewVerdict.APPROVE), actor(TeamRole.QA));
        assertThrows(ConflictException.class, () -> reviews.reviewDecision(gate.getId(), decision(0, TeamRole.SA, GateReviewVerdict.REWORK), actor(TeamRole.SA)));
        assertEquals(2, receiptCount());
        assertEquals(GateReviewSlotStatus.PENDING, slots.findByCycleId(savedCycle().getId()).stream()
                .filter(s -> s.getReviewerRole() == TeamRole.SA).findFirst().orElseThrow().getStatus());
    }
}
