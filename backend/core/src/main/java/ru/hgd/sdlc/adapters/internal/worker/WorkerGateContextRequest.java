package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;

import java.util.Objects;
import java.util.UUID;

record WorkerGateContextRequest(@JsonProperty("worker_id") String workerId,
                                @JsonProperty("incarnation_id") UUID incarnationId,
                                @JsonProperty("gate_id") UUID gateId,
                                CreateGateReviewCommentCommand selection) {
    record Confirmation(@JsonProperty("context_signature") String contextSignature) {
        Confirmation {
            Objects.requireNonNull(contextSignature, "Confirmed context signature is required");
        }
    }
}
