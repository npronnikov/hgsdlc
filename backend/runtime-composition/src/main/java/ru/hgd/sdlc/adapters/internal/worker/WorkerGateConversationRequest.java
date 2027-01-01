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
            @JsonProperty("conversation_id") UUID conversationId, @JsonProperty("idempotency_key") String key) {
        Ask(Identity destination, GateAskCommand command) {
            this(destination.workerId(), destination.incarnationId(), command.question(), command.selectedDiff(),
                    command.model(), command.conversationId(), command.idempotencyKey());
        }
    }

    record Models(@JsonProperty("worker_id") String workerId, @JsonProperty("incarnation_id") UUID incarnationId) {
        Models(Identity destination) {
            this(destination.workerId(), destination.incarnationId());
        }
    }
}
