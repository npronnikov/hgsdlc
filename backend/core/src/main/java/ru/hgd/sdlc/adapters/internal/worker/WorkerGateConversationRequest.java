package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.UUID;

final class WorkerGateConversationRequest {
    static final String PATH = WorkerRunWorkspaceRequest.PATH + "gates/{gateId}/";
    static final String NDJSON = "application/x-ndjson";

    private WorkerGateConversationRequest() {
    }

    record Ask(@JsonProperty("worker_id") String workerId, @JsonProperty("incarnation_id") UUID incarnationId,
            String question, @JsonProperty("selected_diff") String selectedDiff, String model,
            @JsonProperty("session_id") String sessionId) {
        Ask(Identity destination, GateAskCommand command) {
            this(destination.workerId(), destination.incarnationId(), command.question(), command.selectedDiff(),
                    command.model(), command.sessionId());
        }
    }

    record Models(@JsonProperty("worker_id") String workerId, @JsonProperty("incarnation_id") UUID incarnationId,
            @JsonProperty("session_id") String sessionId) {
        Models(Identity destination, String sessionId) {
            this(destination.workerId(), destination.incarnationId(), sessionId);
        }
    }
}
