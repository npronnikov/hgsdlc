package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class GateTxServiceTest {

    @Test
    void startTakeoverRejectsCompetingGateDecisionAfterBaselinePersistence() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .status(GateStatus.AWAITING_DECISION)
                .resourceVersion(3L)
                .payloadJson("{}")
                .build();
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(gateRepository.findByIdForUpdate(gateId)).thenReturn(Optional.of(gate));
        GateTxService service = service(gateRepository, new JsonPayloads(new ObjectMapper()));
        long postBaselineVersion = service.persistReviewBaseline(
                gateId,
                3L,
                Map.of(
                        "review_base_head_shas", Map.of("main", "original"),
                        "review_base_head_sha", "original"
                )
        );
        Assertions.assertEquals(4L, postBaselineVersion);

        gate.setStatus(GateStatus.APPROVED);
        gate.setResourceVersion(5L);
        gate.setPayloadJson("{\"decision\":\"approve\"}");
        Mockito.clearInvocations(gateRepository);

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.startTakeover(
                        runId, gateId, executionId, postBaselineVersion, Map.of("takeover_mode", "local")
                )
        );

        Assertions.assertEquals(GateStatus.APPROVED, gate.getStatus());
        Assertions.assertEquals("{\"decision\":\"approve\"}", gate.getPayloadJson());
        Mockito.verify(gateRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void startTakeoverRejectsNonAwaitingStatusAtExpectedVersion() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .status(GateStatus.REWORK_REQUESTED)
                .resourceVersion(5L)
                .payloadJson("{\"concurrent\":true}")
                .build();
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        GateTxService service = service(gateRepository, new JsonPayloads(new ObjectMapper()));

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.startTakeover(runId, gateId, executionId, 5L, Map.of("takeover_mode", "local"))
        );

        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, gate.getStatus());
        Assertions.assertEquals("{\"concurrent\":true}", gate.getPayloadJson());
        Mockito.verify(gateRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void persistReviewBaselineUpdatesPayloadAtExpectedVersion() {
        UUID gateId = UUID.randomUUID();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .resourceVersion(3L)
                .payloadJson("{}")
                .build();
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        Mockito.when(gateRepository.findByIdForUpdate(gateId)).thenReturn(Optional.of(gate));
        GateTxService service = service(gateRepository, new JsonPayloads(new ObjectMapper()));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("review_base_head_shas", Map.of("main", "original"));
        payload.put("review_base_head_sha", "original");

        long result = service.persistReviewBaseline(gateId, 3L, payload);

        Assertions.assertEquals(4L, result);
        Assertions.assertEquals(
                "{\"review_base_head_shas\":{\"main\":\"original\"},\"review_base_head_sha\":\"original\"}",
                gate.getPayloadJson()
        );
        Mockito.verify(gateRepository).save(gate);
    }

    @Test
    void persistReviewBaselineRejectsUnexpectedVersion() {
        UUID gateId = UUID.randomUUID();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .resourceVersion(4L)
                .payloadJson("{}")
                .build();
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        Mockito.when(gateRepository.findByIdForUpdate(gateId)).thenReturn(Optional.of(gate));
        GateTxService service = service(gateRepository, new JsonPayloads(new ObjectMapper()));

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.persistReviewBaseline(gateId, 3L, Map.of())
        );

        Mockito.verify(gateRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void persistReviewBaselineDoesNotSaveUnchangedPayload() {
        UUID gateId = UUID.randomUUID();
        JsonPayloads jsonPayloads = new JsonPayloads(new ObjectMapper());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("review_base_head_shas", Map.of("main", "original"));
        payload.put("review_base_head_sha", "original");
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .resourceVersion(4L)
                .payloadJson(jsonPayloads.toJson(payload))
                .build();
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        Mockito.when(gateRepository.findByIdForUpdate(gateId)).thenReturn(Optional.of(gate));
        GateTxService service = service(gateRepository, jsonPayloads);

        long result = service.persistReviewBaseline(gateId, 4L, payload);

        Assertions.assertEquals(4L, result);
        Mockito.verify(gateRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void reviewBaselineKeepsWorkerCommandHistoryAndUnknownPayloadFields() throws Exception {
        UUID gateId = UUID.randomUUID();
        var original = """
                {"worker_commands":[{"command_id":"preserved","status":"CONFLICT"}],
                 "future_field":{"version":3},"review_base_head_sha":"old"}
                """;
        var gate = GateInstanceEntity.builder().id(gateId).resourceVersion(4L).payloadJson(original).build();
        var gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        Mockito.when(gateRepository.findByIdForUpdate(gateId)).thenReturn(Optional.of(gate));
        var mapper = new ObjectMapper();
        var service = service(gateRepository, new JsonPayloads(mapper));

        Assertions.assertEquals(5L, service.persistReviewBaseline(gateId, 4L, Map.of(
                "review_base_head_sha", "new", "worker_commands", java.util.List.of())));
        var result = mapper.readTree(gate.getPayloadJson());
        Assertions.assertEquals(mapper.readTree(original).path("worker_commands"), result.path("worker_commands"));
        Assertions.assertEquals(mapper.readTree(original).path("future_field"), result.path("future_field"));
        Assertions.assertEquals("new", result.path("review_base_head_sha").asText());
    }

    private GateTxService service(
            ExecutionGateInstanceRepository gateRepository,
            JsonPayloads jsonPayloads
    ) {
        return new GateTxService(
                Mockito.mock(ExecutionRunRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                gateRepository,
                Mockito.mock(ExecutionAuditEventRepository.class),
                jsonPayloads,
                Mockito.mock(AfterCommitHookDispatcher.class)
        , new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())));
    }
}
