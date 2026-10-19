package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.*;
import org.mockito.Mockito;
import java.util.*;
import java.time.Instant;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.shared.ConflictException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class GateReviewOutcomeTxServiceTest {
    final ExecutionGateInstanceRepository gates = Mockito.mock(ExecutionGateInstanceRepository.class);
    final ExecutionRunRepository runs = Mockito.mock(ExecutionRunRepository.class);
    final GateReviewCycleRepository cycles = Mockito.mock(GateReviewCycleRepository.class);
    final GateReviewSlotRepository slots = Mockito.mock(GateReviewSlotRepository.class);
    final GateReviewOutcomeTxService service = new GateReviewOutcomeTxService(gates, runs, cycles, slots,
            new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()), new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())));
    GateInstanceEntity gate;
    RunEntity run;
    GateReviewCycleEntity cycle;
    GateReviewSlotEntity slot;

    @BeforeEach void setup() {
        run = RunEntity.builder().id(UUID.randomUUID()).currentNodeId("review").status(RunStatus.WAITING_GATE)
                .launchParamsJson("{\"human_approval_contract\":\"role_review_v1\"}").build();
        gate = GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId()).nodeId("review")
                .gateKind(GateKind.HUMAN_APPROVAL).status(GateStatus.REVIEW_IN_PROGRESS).assigneeRole("TEAM_MEMBER")
                .payloadJson("{\"human_approval_contract\":\"role_review_v1\",\"reviewers\":[\"QA\"]}").build();
        cycle = GateReviewCycleEntity.builder().id(UUID.randomUUID()).gateId(gate.getId())
                .initialVerdict(GateReviewVerdict.APPROVE).status(GateReviewCycleStatus.COMPLETED_UNANIMOUS)
                .initiatedByUserId(UUID.randomUUID()).initiatedByUsername("initial-user")
                .initialDecisionPayloadJson("{}").completedAt(Instant.now()).resourceVersion(4).build();
        slot = GateReviewSlotEntity.builder().id(UUID.randomUUID()).reviewCycleId(cycle.getId()).reviewerRole(TeamRole.QA)
                .status(GateReviewSlotStatus.APPROVED).reviewerUserId(UUID.randomUUID()).reviewerUsername("qa")
                .decidedAt(Instant.now()).build();
        when(gates.findByIdForUpdate(gate.getId())).thenReturn(Optional.of(gate));
        when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        when(cycles.findByIdForUpdate(cycle.getId())).thenReturn(Optional.of(cycle));
        when(slots.findByCycleId(cycle.getId())).thenReturn(List.of(slot));
    }

    @Test void completeMatchingOutcomeRetainsSeparateSystemAndInitiator() {
        var result = service.prepare(gate.getId(), cycle.getId());
        assertEquals(ActorType.SYSTEM, result.execution().actorType());
        assertEquals("gate-review-system", result.execution().actorId());
        assertEquals(cycle.getInitiatedByUserId(), result.execution().initiatedByUserId());
        assertEquals("initial-user", result.execution().initiatedByUsername());
        assertEquals(4L, result.execution().cycleVersion());
    }
    @Test void disagreementIncompleteWrongCycleAndMissingSlotAreRejected() {
        slot.setStatus(GateReviewSlotStatus.REWORK_REQUESTED);
        assertThrows(ConflictException.class, () -> service.prepare(gate.getId(), cycle.getId()));
        slot.setStatus(GateReviewSlotStatus.PENDING);
        assertThrows(ConflictException.class, () -> service.prepare(gate.getId(), cycle.getId()));
        slot.setStatus(GateReviewSlotStatus.APPROVED);
        cycle.setGateId(UUID.randomUUID());
        assertThrows(ConflictException.class, () -> service.prepare(gate.getId(), cycle.getId()));
        cycle.setGateId(gate.getId());
        when(slots.findByCycleId(cycle.getId())).thenReturn(List.of());
        assertThrows(ConflictException.class, () -> service.prepare(gate.getId(), cycle.getId()));
    }
    @Test void currentNodeWorkspaceAndCycleVersionAreRechecked() {
        var result = service.prepare(gate.getId(), cycle.getId());
        cycle.setResourceVersion(5);
        assertThrows(ConflictException.class, () -> service.validateExecution(gate, run, result.execution(), GateReviewVerdict.APPROVE));
        cycle.setResourceVersion(4);
        run.setCurrentNodeId("another");
        assertThrows(ConflictException.class, () -> service.prepare(gate.getId(), cycle.getId()));
        run.setCurrentNodeId("review");
        run.setClearedAt(Instant.now());
        assertThrows(ConflictException.class, () -> service.prepare(gate.getId(), cycle.getId()));
    }
}
