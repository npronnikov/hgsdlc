package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.in.GateCommandStatusUseCase;
import ru.hgd.sdlc.application.execution.result.GateCommandStatusResult;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GateCommandStatusReader implements GateCommandStatusUseCase {
    private final RunOwnerDataQueryService ownerData;
    private final JsonPayloads json;

    @Override
    @Transactional(readOnly = true)
    public GateCommandStatusResult find(UUID gateId, UUID commandId, User user) {
        var gate = ownerData.requireGateView(gateId, user);
        if (gate.getPayloadJson() != null && !gate.getPayloadJson().isBlank()) {
            var payload = json.parse(gate.getPayloadJson(), JsonNode.class);
            if (payload != null) {
                for (var entry : payload.path("worker_commands")) {
                    if (commandId.toString().equals(entry.path("command_id").asText())) {
                        return new GateCommandStatusResult(gateId, gate.getRunId(), commandId,
                                entry.path("status").asText().toLowerCase(Locale.ROOT),
                                readCommandTime(entry, "accepted_at"), readCommandTime(entry, "finished_at"));
                    }
                }
            }
        }
        throw new NotFoundException("Gate command not found");
    }

    private Instant readCommandTime(JsonNode command, String field) {
        String value = command.path(field).asText(null);
        return value == null ? null : Instant.parse(value);
    }
}
