package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.TakeoverActions;
import ru.hgd.sdlc.application.execution.port.in.OwnedRunWorkspaceQueries;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerTakeoverActions;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerExecutionMode.V2Schema.class)
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "standalone", matchIfMissing = true)
@Import(WorkerTakeoverConfiguration.class)
class StandaloneTakeoverConfiguration {
    @Bean
    TakeoverActions standaloneTakeover(AuthorizationViews authorization, OwnedRunWorkspaceQueries queue,
            ObjectProvider<WorkerRegistrationSession> registration, WorkerTakeoverActions commands) {
        return new TakeoverActions() {
            @Override
            public TakeoverResult startTakeover(UUID gateId, StartTakeoverCommand command, User actor, String credential) {
                return commands.start(requireOwnedWork(gateId, actor), gateId, command, actor);
            }

            @Override
            public TakeoverResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User actor, String credential) {
                return commands.complete(requireOwnedWork(gateId, actor), gateId, command, actor);
            }

            private RunWork requireOwnedWork(UUID gateId, User actor) {
                UUID runId = authorization.requireGateRespondSnapshot(gateId, actor).runId();
                var session = registration.getIfAvailable();
                if (session == null || !session.canAccessOwnedWorkspace()) {
                    throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
                }
                return queue.findOwnedRun(session.identity(), runId)
                        .map(OwnedRun::fence)
                        .orElseThrow(() -> new RunWorkerUnavailableException("The assigned Run worker is unavailable"));
            }
        };
    }
}
