package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.junit.jupiter.api.Assertions.*;

class HumanApprovalContractTest {
    private final ObjectMapper configured = new ObjectMapper().enable(JsonParser.Feature.ALLOW_SINGLE_QUOTES);
    private final HumanApprovalContract contract = new HumanApprovalContract(new JsonPayloads(configured));

    @Test void usesConfiguredPayloadMapperForLaunchGateFinalizationAndTakeover() {
        var payload = "{'human_approval_contract':'role_review_v1'}";
        assertDoesNotThrow(() -> contract.requireRun(RunEntity.builder().launchParamsJson(payload).build()));
        var gate = GateInstanceEntity.builder().assigneeRole("QA").payloadJson(payload).build();
        assertDoesNotThrow(() -> contract.requireGate(gate));
        assertDoesNotThrow(() -> contract.requireNoFinalizationIntent(gate));
        gate.setPayloadJson("{'" + GateFinalizationIntent.PAYLOAD_KEY + "':{}}");
        assertThrows(ConflictException.class, () -> contract.requireNoFinalizationIntent(gate));
        assertEquals(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, contract.takeoverOrigin(
                "{'takeover':{'origin_approval_phase':'AWAITING_FINAL_ASSIGNEE_DECISION'}}"));
    }

    @Test void preservesLegacyAndMissingSnapshotRejection() {
        assertThrows(ValidationException.class, () -> contract.requireRun(RunEntity.builder()
                .launchParamsJson("{}").build()));
        assertThrows(ValidationException.class, () -> contract.requireGate(GateInstanceEntity.builder()
                .payloadJson("{\"human_approval_contract\":\"role_review_v1\"}").build()));
        assertThrows(ValidationException.class, () -> contract.takeoverOrigin("{}"));
    }
}
