package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerDebugContinuationClient;
import ru.hgd.sdlc.adapters.rest.runtime.DebugContinuationController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.DebugContinuationOptions;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerDebugContinuation;
import ru.hgd.sdlc.application.execution.service.DebugContinuationReceipts;
import ru.hgd.sdlc.application.execution.service.RoutedDebugContinuation;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;

@Import({DebugContinuationController.class, WorkerDebugContinuationClient.class, DebugContinuationReceipts.class})
class ApiDebugContinuationConfiguration {
    @Bean
    RoutedDebugContinuation routedDebugContinuation(AuthorizationService authorization,
            DebugContinuationRepository continuations, JsonPayloads json, RunOwnerDebugContinuation owner,
            DebugContinuationReceipts receipts) {
        return new RoutedDebugContinuation(authorization, continuations, json, owner, receipts);
    }

    @Bean
    DebugContinuationOptions routedDebugContinuationOptions(RunOwnerDebugContinuation owner) {
        return (run, nodeId, credential) -> owner.options(run.getId(), nodeId, credential);
    }
}
