package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {"hgsdlc.application.role=worker",
        "spring.datasource.url=jdbc:h2:mem:hgsdlc_worker_gate_http;MODE=PostgreSQL"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WorkerGateConversationHttpTest {
    @Autowired MockMvc mvc;
    @MockBean AuthService sessions;
    @MockBean AuthorizationService authorization;
    @MockBean ExecutionGateReviewUseCase reviews;
    @MockBean RuntimeCommandService commands;
    @MockBean ExecutionGateInstanceRepository gates;
    @MockBean RunWorkerQueueRepository queue;
    @MockBean WorkerRegistrationSession registration;

    @Test
    void checksCredentialsCurrentAssignmentGateMembershipAndPermissionsBeforeLiveConversation() throws Exception {
        var runId = UUID.randomUUID();
        var gateId = UUID.randomUUID();
        var identity = new Identity("worker-0", UUID.randomUUID());
        var token = UUID.randomUUID().toString();
        var actor = mock(User.class);
        when(actor.isEnabled()).thenReturn(true);
        when(sessions.authenticate(token)).thenReturn(actor);
        when(registration.identity()).thenReturn(identity);
        when(registration.canAccessOwnedWorkspace()).thenReturn(true);
        var base = "/internal/worker/runs/" + runId + "/gates/" + gateId;
        String body = """
                {"worker_id":"worker-0","incarnation_id":"%s","question":"why","session_id":"active"}
                """;
        mvc.perform(post(base + "/ask").contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted(identity.incarnationId())))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(base + "/ask").contentType(MediaType.APPLICATION_JSON).content(body.formatted(UUID.randomUUID()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("X-HGSDLC-Worker-Route", "stale"));
        mvc.perform(post(base + "/models").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("X-HGSDLC-Worker-Route", "stale"));
        verifyNoInteractions(reviews);
        var fence = new RunWork(runId, identity.workerId(), identity.incarnationId(), 1L, "prepare", null);
        when(queue.findOwnedRun(identity, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(fence, RunStatus.WAITING_GATE)));
        when(gates.findRunIdByGateId(gateId)).thenReturn(Optional.of(UUID.randomUUID()));
        mvc.perform(post(base + "/ask").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound());
        when(gates.findRunIdByGateId(gateId)).thenReturn(Optional.of(runId));
        doThrow(new ForbiddenException("Ask permission revoked")).doNothing()
                .when(reviews).requireAssistantMutationAccess(gateId, actor);
        mvc.perform(post(base + "/ask/stream").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.APPLICATION_NDJSON).content(body.formatted(identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.message").value("Ask permission revoked"));
        when(authorization.requireGateRespond(gateId, actor)).thenThrow(new ForbiddenException("Gate access revoked"))
                .thenReturn(null);
        mvc.perform(post(base + "/models").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.message").value("Gate access revoked"));
        var command = new GateAskCommand("why", null, null, "active");
        when(commands.askGate(runId, gateId, command, null, actor)).thenReturn(new GateAskResult("worker answer"));
        mvc.perform(post(base + "/ask").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("worker answer"));
        doAnswer(call -> {
            Consumer<GateAskStreamEvent> events = call.getArgument(5);
            events.accept(new GateAskStreamEvent("message", "worker chunk"));
            return null;
        }).when(commands).streamGateAsk(eq(runId), eq(gateId), eq(command), eq(null), eq(actor), any());
        var streaming = mvc.perform(post(base + "/ask/stream").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_NDJSON).content(body.formatted(identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(streaming)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_NDJSON))
                .andExpect(content().string("{\"type\":\"message\",\"data\":\"worker chunk\"}\n"));
    }
}
