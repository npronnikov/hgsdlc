package ru.hgd.sdlc.bootstrap.api;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import ru.hgd.sdlc.adapters.internal.worker.WorkerDebugContinuationClient;
import ru.hgd.sdlc.adapters.rest.runtime.DebugContinuationController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.DebugContinuationOptions;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerDebugContinuation;
import ru.hgd.sdlc.application.execution.service.DebugContinuationReceipts;
import ru.hgd.sdlc.application.execution.service.RoutedDebugContinuation;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;

@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
@Import({DebugContinuationController.class, WorkerDebugContinuationClient.class, DebugContinuationReceipts.class})
public class ApiDebugContinuationConfiguration {
    @Bean
    RoutedDebugContinuation routedDebugContinuation(AuthorizationService authorization,
            DebugContinuationRepository continuations, JsonPayloads json, RunOwnerDebugContinuation owner,
            DebugContinuationReceipts receipts) {
        return new RoutedDebugContinuation(authorization, continuations, json, owner, receipts);
    }

    @Bean
    @Primary
    DebugContinuationOptions routedDebugContinuationOptions(RunOwnerDebugContinuation owner) {
        return (runId, nodeId, credential, actor) -> owner.options(runId, nodeId, credential);
    }
}
