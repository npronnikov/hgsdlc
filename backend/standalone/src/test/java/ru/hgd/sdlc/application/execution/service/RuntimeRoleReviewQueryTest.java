package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.dashboard.OverviewActors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeRoleReviewQueryTest extends GateReviewDecisionTestBase {
    @Autowired RuntimeQueryService query;
    @Autowired ru.hgd.sdlc.application.dashboard.OverviewService overview;
    @Autowired ru.hgd.sdlc.application.execution.RunStateTxService state;
    @Autowired GateReviewQueryService reviewQuery;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = TeamRole.class,
            names = {"TEAM_MEMBER", "DEV", "QA", "SA"})
    void defaultApprovalIncludesGeneralTeamRolesInPermissionsAndInbox(TeamRole role) {
        run.setFlowSnapshotJson(FLOW.replace("\"assignee\":\"DEV\",", ""));
        run = runRepository.save(run);
        gate.setAssigneeRole("TEAM_MEMBER");
        gate = gateInstanceRepository.save(gate);
        var user = actor(role);

        var review = reviewQuery.getReview(gate.getId(), user);
        assertTrue(review.permissions().canApprove());
        assertTrue(review.permissions().canRework());
        assertTrue(review.permissions().canStartReview());
        assertTrue(review.permissions().canTakeover());
        assertTrue(review.permissions().canComment());
        assertEquals(1, query.findGateInbox(user).size());
        assertDoesNotThrow(() -> reviewQuery.requireAssistantMutationAccess(gate.getId(), user));

        run.setFlowSnapshotJson(FLOW.replace("\"assignee\":\"DEV\"", "\"assignee\":\"TEAM_MEMBER\""));
        run = runRepository.save(run);
        assertEquals(role == TeamRole.TEAM_MEMBER, reviewQuery.getReview(gate.getId(), user).permissions().canApprove());
        assertEquals(role == TeamRole.TEAM_MEMBER ? 1 : 0, query.findGateInbox(user).size());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = TeamRole.class,
            names = {"TEAM_MEMBER", "DEV", "QA", "SA"})
    void inputInboxUsesAllEffectiveRolesInsteadOfFirstStoredRole(TeamRole role) {
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"approval\",\"node_kind\":\"human_input\"}]}");
        run = runRepository.save(run);
        gate.setGateKind(GateKind.HUMAN_INPUT);
        gate.setStatus(GateStatus.AWAITING_INPUT);
        gate.setAssigneeRole("TEAM_MEMBER");
        gate = gateInstanceRepository.save(gate);
        var user = actor(role);

        assertEquals(1, query.findGateInbox(user).size());
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"approval\",\"node_kind\":\"human_input\","
                + "\"allowed_roles\":[\"QA\",\"SA\"]}]}");
        run = runRepository.save(run);
        gate.setAssigneeRole("QA");
        gate = gateInstanceRepository.save(gate);
        assertEquals(role == TeamRole.QA || role == TeamRole.SA ? 1 : 0, query.findGateInbox(user).size());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = GateStatus.class, names = {
            "AWAITING_ASSIGNEE_DECISION", "REVIEW_IN_PROGRESS", "AWAITING_FINAL_ASSIGNEE_DECISION"})
    void cancelClosesEachApprovalPhaseAndRetainsCycleHistory(GateStatus phase) {
        if (phase != GateStatus.AWAITING_ASSIGNEE_DECISION) start(GateReviewVerdict.APPROVE);
        gate = savedGate();
        gate.setStatus(phase);
        gateInstanceRepository.save(gate);
        state.cancelRun(run.getId(), "test");
        assertEquals(GateStatus.CANCELLED, savedGate().getStatus());
        assertTrue(query.findCurrentGate(run.getId()).isEmpty());
        assertTrue(query.findGateInbox(assignee).isEmpty());
        if (phase != GateStatus.AWAITING_ASSIGNEE_DECISION) {
            assertTrue(cycles.findByGateId(gate.getId()).isPresent());
            assertEquals(2, slots.findByCycleId(savedCycle().getId()).size());
        }
    }

    @Test void overviewCountsEachApprovalActionPhaseAsAwaitingDecision() {
        for (var phase : List.of(GateStatus.AWAITING_ASSIGNEE_DECISION,
                GateStatus.REVIEW_IN_PROGRESS, GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION)) {
            var viewer = assignee;
            if (phase == GateStatus.REVIEW_IN_PROGRESS) {
                start(GateReviewVerdict.APPROVE);
                viewer = actor(TeamRole.QA);
            } else {
                gate = savedGate();
                gate.setStatus(phase);
                gateInstanceRepository.save(gate);
            }
            var result = overview.getOverview(OverviewActors.from(viewer));
            assertEquals(1, result.metrics().awaitingDecisionGates());
            assertEquals(phase.name().toLowerCase(), result.gateInbox().getFirst().status());
        }
    }

    @Test void currentGateAndBatchKeepAllApprovalPhasesVisible() {
        for (var phase : List.of(GateStatus.AWAITING_ASSIGNEE_DECISION,
                GateStatus.REVIEW_IN_PROGRESS, GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION)) {
            gate.setStatus(phase);
            gate = gateInstanceRepository.save(gate);
            assertEquals(gate.getId(), query.findCurrentGate(run.getId()).orElseThrow().getId());
            assertEquals(phase, query.findCurrentGates(List.of(run.getId())).get(run.getId()).getStatus());
        }
        gate.setStatus(GateStatus.APPROVED);
        gateInstanceRepository.save(gate);
        assertTrue(query.findCurrentGate(run.getId()).isEmpty());
        assertTrue(query.findCurrentGates(List.of(run.getId())).isEmpty());
    }

    @Test void inboxUsesExactCandidatesAndOwnedUnfinishedSlotsWithCurrentAccess() {
        var qa = actor(TeamRole.QA);
        var otherQa = actor(TeamRole.QA);
        assertEquals(1, query.findGateInbox(assignee).size());
        assertTrue(query.findGateInbox(qa).isEmpty());
        start(GateReviewVerdict.APPROVE);
        assertEquals(1, query.findGateInbox(qa).size());
        assertTrue(query.findGateInbox(assignee).isEmpty());
        assertTrue(query.findGateInbox(actor(TeamRole.TEAM_MEMBER)).isEmpty());
        var slot = slots.findByCycleId(savedCycle().getId()).stream()
                .filter(s -> s.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        slot.setReviewerUserId(qa.getId());
        slot.setReviewerUsername(qa.getUsername());
        slot.setStatus(GateReviewSlotStatus.IN_PROGRESS);
        slots.save(slot);
        assertTrue(query.findGateInbox(otherQa).isEmpty());
        qa.setTeamRole(TeamRole.DEV);
        assertEquals(1, query.findGateInbox(qa).size());
        qa.setEnabled(false);
        assertTrue(query.findGateInbox(qa).isEmpty());
        qa.setEnabled(true);
        qa.setTeamId(createTeam("foreign-review").getId());
        assertTrue(query.findGateInbox(qa).isEmpty());
        qa.setTeamId(teamId);
        slot = slots.findByCycleId(savedCycle().getId()).stream()
                .filter(s -> s.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        slot.setStatus(GateReviewSlotStatus.APPROVED);
        slots.save(slot);
        assertTrue(query.findGateInbox(qa).isEmpty());
        gate = savedGate();
        gate.setStatus(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION);
        gateInstanceRepository.save(gate);
        assertEquals(1, query.findGateInbox(assignee).size());
        assertTrue(query.findGateInbox(otherQa).isEmpty());
    }
}
