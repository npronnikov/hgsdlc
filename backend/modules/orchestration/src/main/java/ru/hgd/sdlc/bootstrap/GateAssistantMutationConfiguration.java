package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.domain.shared.NotFoundException;

/** Owner-scoped Assistant mutation admission, imported by the Worker HTTP configuration. */
public class GateAssistantMutationConfiguration {
    @Bean
    GateAssistantMutationAccess workerGateAssistantAccess(ExecutionGateInstanceRepository gates, GateReviewPolicyService policy) {
        return (id, actor) -> {
            var gate = gates.findById(id).orElseThrow(() -> new NotFoundException("Gate not found: " + id));
            policy.requireAssistantMutationAccess(gate, actor);
        };
    }
}
