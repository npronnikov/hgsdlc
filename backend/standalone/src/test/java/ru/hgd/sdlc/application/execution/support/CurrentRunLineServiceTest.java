package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CurrentRunLineServiceTest {
    private final UUID runId = UUID.randomUUID();
    private ExecutionNodeExecutionRepository executions;
    private ExecutionAuditEventRepository auditEvents;
    private CurrentRunLineService service;
    private final List<NodeExecutionEntity> attempts = new ArrayList<>();
    private final List<AuditEventEntity> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        executions = Mockito.mock(ExecutionNodeExecutionRepository.class);
        auditEvents = Mockito.mock(ExecutionAuditEventRepository.class);
        service = new CurrentRunLineService(executions, auditEvents);
        Mockito.when(executions.findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(
                        Mockito.eq(runId), Mockito.anyString(), Mockito.eq(NodeExecutionStatus.SUCCEEDED)))
                .thenAnswer(invocation -> attempts.stream()
                        .filter(attempt -> runId.equals(attempt.getRunId()))
                        .filter(attempt -> invocation.getArgument(1).equals(attempt.getNodeId()))
                        .filter(attempt -> Boolean.TRUE.equals(attempt.getCurrentLine()))
                        .filter(attempt -> attempt.getStatus() == NodeExecutionStatus.SUCCEEDED)
                        .max(Comparator.comparingInt(NodeExecutionEntity::getAttemptNo)));
        Mockito.when(executions.findByIdAndRunId(Mockito.any(), Mockito.eq(runId)))
                .thenAnswer(invocation -> attempts.stream()
                        .filter(attempt -> attempt.getId().equals(invocation.getArgument(0)))
                        .filter(attempt -> runId.equals(attempt.getRunId()))
                        .findFirst());
        Mockito.when(executions.findByRunIdAndIdIn(Mockito.eq(runId), Mockito.anyCollection()))
                .thenAnswer(invocation -> {
                    java.util.Collection<UUID> ids = invocation.getArgument(1);
                    return attempts.stream()
                            .filter(attempt -> runId.equals(attempt.getRunId()))
                            .filter(attempt -> ids.contains(attempt.getId()))
                            .toList();
                });
        Mockito.when(auditEvents.findByRunIdAndEventTypeInOrderBySequenceNoAsc(runId, List.of("node_execution_started")))
                .thenAnswer(ignored -> events.stream().filter(event -> "node_execution_started".equals(event.getEventType())).toList());
    }

    @Test
    void selectsLatestActiveSucceededAttemptAndAuditOrderedSuffix() {
        NodeExecutionEntity oneOne = addAttempt("1", 1, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity twoOne = addAttempt("2", 1, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity threeOne = addAttempt("3", 1, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity twoTwo = addAttempt("2", 2, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity threeTwo = addAttempt("3", 2, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity source = addAttempt("gate", 1, NodeExecutionStatus.WAITING_GATE, true);
        addStartedEvents(oneOne, twoOne, threeOne, twoTwo, threeTwo, source);

        assertEquals(twoTwo.getId(), service.latestActiveSucceeded(runId, "2").orElseThrow().getId());
        assertEquals(List.of(twoTwo.getId(), threeTwo.getId(), source.getId()),
                service.activeSuffixInclusive(runId, twoTwo.getId(), source.getId()));
    }

    @Test
    void excludedSuccessDoesNotWinAndNewAttemptBecomesLatest() {
        NodeExecutionEntity twoOne = addAttempt("2", 1, NodeExecutionStatus.SUCCEEDED, false);
        NodeExecutionEntity twoTwo = addAttempt("2", 2, NodeExecutionStatus.SUCCEEDED, false);
        assertEquals(Optional.empty(), service.latestActiveSucceeded(runId, "2"));

        NodeExecutionEntity twoThree = addAttempt("2", 3, NodeExecutionStatus.SUCCEEDED, true);
        assertEquals(twoThree.getId(), service.latestActiveSucceeded(runId, "2").orElseThrow().getId());
    }

    @Test
    void activeSuffixUsesAuditSequenceWhenStartedTimesTieAndSkipsExcludedAttempts() {
        NodeExecutionEntity anchor = addAttempt("2", 2, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity skipped = addAttempt("3", 1, NodeExecutionStatus.SUCCEEDED, false);
        NodeExecutionEntity later = addAttempt("3", 2, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity source = addAttempt("gate", 1, NodeExecutionStatus.WAITING_GATE, true);
        // All attempts have the same started_at. Audit sequence, rather than timestamp or attempt number, decides order.
        addStartedEvents(anchor, skipped, later, source);

        assertEquals(List.of(anchor.getId(), later.getId(), source.getId()),
                service.activeSuffixInclusive(runId, anchor.getId(), source.getId()));
    }

    @Test
    void activeSuffixReadsExecutionsWithoutPerEventLookups() {
        NodeExecutionEntity anchor = addAttempt("2", 2, NodeExecutionStatus.SUCCEEDED, true);
        List<UUID> expected = new ArrayList<>();
        expected.add(anchor.getId());
        List<NodeExecutionEntity> ordered = new ArrayList<>();
        ordered.add(anchor);
        for (int i = 0; i < 12; i++) {
            NodeExecutionEntity execution = addAttempt("3", i + 1, NodeExecutionStatus.SUCCEEDED, i % 3 != 0);
            ordered.add(execution);
            if (Boolean.TRUE.equals(execution.getCurrentLine())) {
                expected.add(execution.getId());
            }
        }
        NodeExecutionEntity source = addAttempt("gate", 1, NodeExecutionStatus.WAITING_GATE, true);
        ordered.add(source);
        expected.add(source.getId());
        events.add(AuditEventEntity.builder().eventType("transition_applied").nodeExecutionId(source.getId()).build());
        addStartedEvents(ordered.toArray(NodeExecutionEntity[]::new));
        java.util.Collections.reverse(attempts); // Batch query order must not decide suffix order.

        assertEquals(expected, service.activeSuffixInclusive(runId, anchor.getId(), source.getId()));
        Mockito.verify(executions, Mockito.never()).findByIdAndRunId(Mockito.any(), Mockito.any());
        Mockito.verify(executions, Mockito.times(1))
                .findByRunIdAndIdIn(Mockito.eq(runId), Mockito.anyCollection());
        Mockito.verify(auditEvents, Mockito.never()).findByRunIdOrderBySequenceNoAsc(runId);
    }

    @Test
    void rejectsMissingInactiveForeignAndOutOfOrderEndpoints() {
        NodeExecutionEntity anchor = addAttempt("2", 1, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity source = addAttempt("gate", 1, NodeExecutionStatus.WAITING_GATE, true);
        addStartedEvents(anchor, source);
        assertThrows(ConflictException.class,
                () -> service.activeSuffixInclusive(runId, UUID.randomUUID(), source.getId()));
        assertThrows(ConflictException.class,
                () -> service.activeSuffixInclusive(runId, anchor.getId(), UUID.randomUUID()));

        source.setCurrentLine(false);
        assertThrows(ConflictException.class,
                () -> service.activeSuffixInclusive(runId, anchor.getId(), source.getId()));
        source.setCurrentLine(true);
        anchor.setRunId(UUID.randomUUID());
        assertThrows(ConflictException.class,
                () -> service.activeSuffixInclusive(runId, anchor.getId(), source.getId()));
        anchor.setRunId(runId);
        events.clear();
        addStartedEvents(source, anchor);
        assertThrows(ConflictException.class,
                () -> service.activeSuffixInclusive(runId, anchor.getId(), source.getId()));
    }

    @Test
    void manualRetrySuffixContainsOnlyActiveFailedAttempt() {
        NodeExecutionEntity failed = addAttempt("2", 2, NodeExecutionStatus.FAILED, true);
        assertEquals(List.of(failed.getId()), service.failedRetrySuffix(runId, failed.getId()));
        failed.setCurrentLine(false);
        assertThrows(ConflictException.class, () -> service.failedRetrySuffix(runId, failed.getId()));
        failed.setCurrentLine(true);
        failed.setStatus(NodeExecutionStatus.SUCCEEDED);
        assertThrows(ConflictException.class, () -> service.failedRetrySuffix(runId, failed.getId()));
    }

    @Test
    void debugSuffixStartsAtExactActiveAttemptAndUsesAuditOrder() {
        NodeExecutionEntity firstA = addAttempt("A", 1, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity firstB = addAttempt("B", 1, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity secondA = addAttempt("A", 2, NodeExecutionStatus.FAILED, true);
        NodeExecutionEntity excluded = addAttempt("X", 1, NodeExecutionStatus.SUCCEEDED, false);
        NodeExecutionEntity firstC = addAttempt("C", 1, NodeExecutionStatus.CANCELLED, true);
        addStartedEvents(firstA, firstB, secondA, excluded, firstC);

        assertEquals(List.of(firstA.getId(), firstB.getId(), secondA.getId(), firstC.getId()),
                service.activeSuffixFromAnchor(runId, firstA.getId()));
        assertEquals(List.of(secondA.getId(), firstC.getId()),
                service.activeSuffixFromAnchor(runId, secondA.getId()));
        excluded.setCurrentLine(true);
        assertEquals(List.of(secondA.getId(), excluded.getId(), firstC.getId()),
                service.activeSuffixFromAnchor(runId, secondA.getId()));
    }

    @Test
    void debugSuffixRejectsExcludedForeignOrUnstartedAnchor() {
        NodeExecutionEntity active = addAttempt("A", 1, NodeExecutionStatus.SUCCEEDED, true);
        NodeExecutionEntity excluded = addAttempt("A", 2, NodeExecutionStatus.SUCCEEDED, false);
        addStartedEvents(active, excluded);

        assertThrows(ConflictException.class, () -> service.activeSuffixFromAnchor(runId, excluded.getId()));
        assertThrows(ConflictException.class, () -> service.activeSuffixFromAnchor(runId, UUID.randomUUID()));
        events.clear();
        assertThrows(ConflictException.class, () -> service.activeSuffixFromAnchor(runId, active.getId()));
    }

    private NodeExecutionEntity addAttempt(String nodeId, int attemptNo, NodeExecutionStatus status, boolean currentLine) {
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID()).runId(runId).nodeId(nodeId).nodeKind("ai")
                .attemptNo(attemptNo).status(status).currentLine(currentLine)
                .startedAt(Instant.parse("2026-11-04T10:00:00Z")).build();
        attempts.add(execution);
        return execution;
    }

    private void addStartedEvents(NodeExecutionEntity... ordered) {
        for (NodeExecutionEntity execution : ordered) {
            AuditEventEntity event = AuditEventEntity.builder()
                    .id(UUID.randomUUID()).runId(runId).nodeExecutionId(execution.getId())
                    .eventType("node_execution_started").eventTime(execution.getStartedAt())
                    .actorType(ActorType.SYSTEM).build();
            event.setSequenceNo(events.size() + 1L);
            events.add(event);
        }
    }
}
