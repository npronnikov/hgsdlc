package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateReviewDiscussionSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class GateReworkInstructionServiceTest {
    private final JsonPayloads json = new JsonPayloads(new ObjectMapper());
    private final GateReworkInstructionService service = new GateReworkInstructionService(
            mock(GateReviewCycleRepository.class), mock(GateReviewSlotRepository.class),
            json, new GateReviewInstructionBuilder(json), new GateReviewDiscussionSnapshot(json));
    private final List<GateReviewCommentEntity> comments = List.of(
            GateReviewCommentEntity.builder().id(UUID.randomUUID()).authorUsername("qa").authorRole("QA")
                    .body("unchecked general discussion").createdAt(Instant.now()).build());

    @Test
    void explicitlyComposedApprovalInstructionIsUsedVerbatimWithoutSavedCommentsOrDecisionEvidence() {
        var gate = GateInstanceEntity.builder().id(UUID.randomUUID()).gateKind(GateKind.HUMAN_APPROVAL).build();
        var command = new ReworkGateCommand(1L, "decision evidence", "  Selected code instruction\n  exact formatting  ",
                true, "new_session", List.of(), true);
        assertEquals(command.instruction(), service.build(gate, command, GateDecisionExecution.human("owner"), comments));
    }

    @Test
    void absentAndFalseFlagPreserveLegacyApprovalCommentAndEvidenceComposition() {
        var gate = GateInstanceEntity.builder().id(UUID.randomUUID()).gateKind(GateKind.HUMAN_APPROVAL).build();
        for (Boolean included : new Boolean[] { null, false }) {
            var command = new ReworkGateCommand(1L, "decision evidence", "manual instruction", true, "new_session", List.of(), included);
            String instruction = service.build(gate, command, GateDecisionExecution.human("owner"), comments);
            assertTrue(instruction.contains("unchecked general discussion"));
            assertTrue(instruction.contains("decision evidence"));
            assertTrue(instruction.contains("manual instruction"));
        }
    }

    @Test
    void inputGateUsesExplicitInstructionVerbatimWhenFlagIsTrue() {
        var gate = GateInstanceEntity.builder().gateKind(GateKind.HUMAN_INPUT).build();
        var command = new ReworkGateCommand(1L, null, "input request", true, "new_session", List.of(), true);
        String instruction = service.build(gate, command, GateDecisionExecution.human("owner"), comments);
        assertEquals(command.instruction(), instruction);
    }
}
