package ru.hgd.sdlc.bootstrap.api;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerDebugContinuationClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerFailureSnapshotClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerMcpDiagnosticsClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerModelCatalogClient;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.DebugContinuationOptions;
import ru.hgd.sdlc.application.execution.port.in.GateConversationActions;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerDebugContinuation;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerGateConversation;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerTakeover;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GatePromptPreview;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.service.DebugContinuationReceipts;
import ru.hgd.sdlc.application.execution.service.RoutedDebugContinuation;
import ru.hgd.sdlc.application.execution.service.RoutedFailureSnapshots;
import ru.hgd.sdlc.application.execution.service.RoutedRunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.service.RoutedTakeover;
import ru.hgd.sdlc.application.execution.service.TakeoverReplyRecovery;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.bootstrap.ApiGateConversationConfiguration;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;
import java.util.function.Consumer;

@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
@Import({ApiGateConversationConfiguration.class, WorkerDebugContinuationClient.class, WorkerFailureSnapshotClient.class,
        RoutedFailureSnapshots.class, RoutedRunFailureSnapshotAvailability.class, WorkerAssistantConversationClient.class,
        WorkerModelCatalogClient.class, WorkerMcpDiagnosticsClient.class, ApiSchedulerTransportConfiguration.class})
public class ApiOwnerTransportConfiguration {
    @Bean
    RoutedDebugContinuation routedDebugContinuation(AuthorizationService authorization,
            DebugContinuationRepository continuations, JsonPayloads json, RunOwnerDebugContinuation owner,
            DebugContinuationReceipts receipts) {
        return new RoutedDebugContinuation(authorization, continuations, json, owner, receipts);
    }

    @Bean
    DebugContinuationOptions routedDebugContinuationOptions(RunOwnerDebugContinuation owner) {
        return (runId, nodeId, credential, actor) -> owner.options(runId, nodeId, credential);
    }

    @Bean
    GateConversationActions routedGateConversation(RunOwnerGateConversation owner) {
        return new GateConversationActions() {
            @Override
            public GateAskResult askGate(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor) {
                return owner.ask(runId, gateId, command, authorization);
            }

            @Override
            public void streamGateAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor,
                    Consumer<GateAskStreamEvent> events) {
                owner.streamAsk(runId, gateId, command, authorization, events);
            }

            @Override
            public GatePromptPreview preview(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor) {
                return owner.preview(runId, gateId, command, authorization);
            }

            @Override
            public GateChatModelStateResult getGateChatModelState(UUID runId, UUID gateId, String authorization, User actor) {
                return owner.models(runId, gateId, authorization);
            }
        };
    }

    @Bean
    RoutedTakeover routedTakeover(AuthorizationService authorization, RunOwnerTakeover owner, TakeoverReplyRecovery recovery) {
        return new RoutedTakeover(authorization, owner, recovery);
    }
}
