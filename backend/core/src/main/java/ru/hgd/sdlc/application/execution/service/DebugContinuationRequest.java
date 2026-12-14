package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class DebugContinuationRequest {
    private DebugContinuationRequest() {}

    public static void validate(String requestKey, UUID checkpointExecutionId) {
        if (requestKey == null || requestKey.isBlank() || requestKey.length() > 128 || checkpointExecutionId == null) {
            throw new ConflictException("INVALID_CONTINUATION_REQUEST");
        }
    }

    public static String body(JsonPayloads json, UUID checkpointExecutionId, long draftVersion, long runVersion) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("checkpoint_node_execution_id", checkpointExecutionId.toString());
        fields.put("expected_draft_resource_version", draftVersion);
        fields.put("expected_run_resource_version", runVersion);
        return json.toJson(fields);
    }

    public static void requireMatch(JsonPayloads json, DebugContinuationEntity operation, String requestBody) {
        var payload = json.parse(operation.getFrozenPayloadJson(), FrozenDebugContinuation.class);
        if (!json.parseMap(requestBody).equals(json.parseMap(payload.requestBodyJson()))) {
            throw new ConflictException("IDEMPOTENCY_KEY_REUSED");
        }
    }
}
