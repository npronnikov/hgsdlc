package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.TakeoverCompletionMode;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.service.HumanTakeoverService;
import ru.hgd.sdlc.application.execution.service.OwnedHumanTakeover;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerTakeoverActions;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class WorkerTakeoverHttpTest {
    @Test
    void fencesTheIncarnationAndActorAndWakesApprovedWorkAfterReleasingTheWriter() throws Exception {
        var identity = new Identity("takeover-owner", UUID.randomUUID());
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        var actor = User.builder().id(UUID.randomUUID()).build();
        var work = new RunWork(runId, identity.workerId(), identity.incarnationId(), 1L, "approval", UUID.randomUUID());
        var session = mock(WorkerRegistrationSession.class);
        when(session.identity()).thenReturn(identity);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var queue = mock(RunWorkerQueueRepository.class);
        when(queue.findOwnedRun(identity, runId)).thenReturn(Optional.of(new OwnedRun(work, RunStatus.HUMAN_TAKEOVER)));
        var gates = mock(ExecutionGateInstanceRepository.class);
        when(gates.findRunIdByGateId(gateId)).thenReturn(Optional.of(runId));
        var activities = new RunActivityRegistry();
        var dispatcher = mock(OwnedRunDispatcher.class);
        var beans = new StaticListableBeanFactory(Map.of("registration", session, "activities", activities,
                "dispatcher", dispatcher));
        var authorization = mock(AuthorizationService.class);
        var service = mock(HumanTakeoverService.class);
        var commands = new OwnedHumanTakeover(authorization, mock(GateDecisionPolicyService.class), service);
        var controller = new WorkerTakeoverController(
                new WorkerRunAccess(beans.getBeanProvider(WorkerRegistrationSession.class), queue, gates),
                new WorkerTakeoverActions(commands, beans.getBeanProvider(RunActivityRegistry.class),
                        beans.getBeanProvider(OwnedRunDispatcher.class)));
        var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();
        var command = new CompleteTakeoverCommand(4L, null, null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE, UUID.randomUUID());
        var mapper = new ObjectMapper();
        String path = "/internal/worker/runs/" + runId + "/takeover-complete";
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null, List.of()));
        try {
            var stale = new WorkerTakeoverRequest.Complete(identity.workerId(), UUID.randomUUID(), gateId, command);
            var rejected = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsBytes(stale))).andReturn().getResponse();
            assertThat(rejected.getStatus()).isEqualTo(503);
            assertThat(rejected.getHeader(WorkerRunWorkspaceRequest.ROUTE_STATUS)).isEqualTo(WorkerRunWorkspaceRequest.STALE);
            verifyNoInteractions(authorization, service, dispatcher);

            var current = new WorkerTakeoverRequest.Complete(identity.workerId(), identity.incarnationId(), gateId, command);
            var encoded = mapper.writeValueAsBytes(current);
            doThrow(new ForbiddenException("Gate access revoked")).doReturn(null)
                    .when(authorization).requireGateRespond(gateId, actor);
            assertThat(mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(encoded))
                    .andReturn().getResponse().getStatus()).isEqualTo(403);
            verifyNoInteractions(service, dispatcher);

            when(service.completeOwnedTakeover(work, gateId, command, actor)).thenAnswer(call -> {
                assertThatThrownBy(() -> activities.enterWhenIdle(runId)).isInstanceOf(RunActivityRegistry.RunStoppingException.class);
                return new GateActionResult(GateInstanceEntity.builder().id(gateId).status(GateStatus.APPROVED).build(),
                        RunEntity.builder().id(runId).status(RunStatus.QUEUED).build());
            });
            when(dispatcher.wake(identity, runId)).thenAnswer(call -> {
                try (var writer = activities.enterWhenIdle(runId)) {
                    return true;
                }
            });
            var result = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(encoded)).andReturn().getResponse();
            assertThat(result.getStatus()).isEqualTo(200);
            assertThat(mapper.readTree(result.getContentAsString()).path("runStatus").asText()).isEqualTo("QUEUED");
            verify(dispatcher).wake(identity, runId);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
