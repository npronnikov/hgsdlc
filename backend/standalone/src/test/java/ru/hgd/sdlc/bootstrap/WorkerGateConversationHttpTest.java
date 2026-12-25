package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.auth.WorkerIdentityQueries;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.port.in.GateConversationUseCase;
import org.springframework.boot.test.mock.mockito.SpyBean;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = WorkerApplication.class, properties = {"hgsdlc.application.role=worker",
        "spring.datasource.url=jdbc:h2:mem:hgsdlc_worker_gate_http;MODE=PostgreSQL"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class WorkerGateConversationHttpTest {
    private static final String VERSION_HEADER = "X-HGSDLC-Worker-Protocol-Version";

    @Autowired MockMvc mvc;
    @MockBean WorkerIdentityQueries sessions;
    @MockBean AuthorizationService authorization;
    @MockBean(name = "workerGateAssistantAccess") GateAssistantMutationAccess reviews;
    @MockBean GateConversationUseCase commands;
    @MockBean ExecutionGateInstanceRepository gates;
    @MockBean RunWorkerQueueRepository queue;
    @SpyBean WorkerRegistrationSession registration;

    @Test
    void checksCredentialsCurrentAssignmentGateMembershipAndPermissionsBeforeLiveConversation() throws Exception {
        var runId = UUID.randomUUID();
        var gateId = UUID.randomUUID();
        var identity = registration.identity();
        var token = UUID.randomUUID().toString();
        var actor = mock(User.class);
        when(actor.isEnabled()).thenReturn(true);
        when(sessions.authenticateSession(token)).thenReturn(new AuthQueryUseCase.AuthenticatedSession(actor, null));
        var base = "/internal/worker/runs/" + runId + "/gates/" + gateId;
        String body = """
                {"worker_id":"%s","incarnation_id":"%s","question":"why","session_id":"active"}
                """;
        mvc.perform(post(base + "/ask").contentType(MediaType.APPLICATION_JSON)
                        .header(VERSION_HEADER, "2").content(body.formatted(identity.workerId(), identity.incarnationId())))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(base + "/ask").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.workerId(), UUID.randomUUID()))
                        .header(VERSION_HEADER, "1").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("X-HGSDLC-Worker-Route", "stale"));
        mvc.perform(post(base + "/models").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.workerId(), identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("X-HGSDLC-Worker-Route", "stale"));
        verifyNoInteractions(reviews);
        var fence = new RunWork(runId, identity.workerId(), identity.incarnationId(), 1L, "prepare", null);
        when(queue.findOwnedRun(identity, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(fence, RunStatus.WAITING_GATE)));
        when(gates.findRunIdByGateId(gateId)).thenReturn(Optional.of(UUID.randomUUID()));
        mvc.perform(post(base + "/ask").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.workerId(), identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound());
        when(gates.findRunIdByGateId(gateId)).thenReturn(Optional.of(runId));
        doThrow(new ForbiddenException("Ask permission revoked")).doNothing()
                .when(reviews).requireAssistantMutationAccess(gateId, actor);
        mvc.perform(post(base + "/ask/stream").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.APPLICATION_NDJSON).content(body.formatted(identity.workerId(), identity.incarnationId()))
                        .header(VERSION_HEADER, "1").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.message").value("Ask permission revoked"));
        when(authorization.requireGateRespondSnapshot(gateId, actor)).thenThrow(new ForbiddenException("Gate access revoked"))
                .thenReturn(null);
        mvc.perform(post(base + "/models").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.workerId(), identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.message").value("Gate access revoked"));
        var command = new GateAskCommand("why", null, null, "active");
        when(commands.askGate(runId, gateId, command, null, actor)).thenReturn(new GateAskResult("worker answer"));
        mvc.perform(post(base + "/ask").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.workerId(), identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("worker answer"));
        mvc.perform(post(base + "/ask").contentType(MediaType.APPLICATION_JSON).content(body.formatted(identity.workerId(), identity.incarnationId()))
                        .header(VERSION_HEADER, "1").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("worker answer"))
                .andExpect(header().string(VERSION_HEADER, "1"));
        doAnswer(call -> {
            Consumer<GateAskStreamEvent> events = call.getArgument(5);
            events.accept(new GateAskStreamEvent("message", "worker chunk"));
            return null;
        }).when(commands).streamGateAsk(eq(runId), eq(gateId), eq(command), eq(null), eq(actor), any());
        var streaming = mvc.perform(post(base + "/ask/stream").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_NDJSON).content(body.formatted(identity.workerId(), identity.incarnationId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(request().asyncStarted()).andReturn();
        streaming.getAsyncResult(30_000L);
        mvc.perform(asyncDispatch(streaming)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_NDJSON))
                .andExpect(content().string("{\"type\":\"message\",\"data\":\"worker chunk\"}\n"));
    }

    @ParameterizedTest
    @MethodSource("unsupportedProtocolHeaders")
    void rejectsUnsupportedProtocolBeforeDecodingTheWorkspaceRequest(List<String> versions) throws Exception {
        org.mockito.Mockito.clearInvocations(registration, queue);
        var token = UUID.randomUUID().toString();
        var actor = mock(User.class);
        when(actor.isEnabled()).thenReturn(true);
        when(sessions.authenticateSession(token)).thenReturn(new AuthQueryUseCase.AuthenticatedSession(actor, null));

        mvc.perform(post("/internal/worker/runs/" + UUID.randomUUID() + "/tree")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).header(VERSION_HEADER, versions.toArray())
                        .contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error.code").value("UNSUPPORTED_WORKER_PROTOCOL_VERSION"))
                .andExpect(header().string(VERSION_HEADER, "1"));

        verifyNoInteractions(reviews, commands);
        org.mockito.Mockito.verify(registration, org.mockito.Mockito.never()).canAccessOwnedWorkspace();
        org.mockito.Mockito.verify(queue, org.mockito.Mockito.never()).findOwnedRun(any(), any());
    }

    private static Stream<List<String>> unsupportedProtocolHeaders() {
        return Stream.of(List.of("2"), List.of(""), List.of("v1"), List.of("1, 1"), List.of("1", "1"));
    }

    @Test
    void leavesPublicAndUnmappedRoutesOutsideTheWorkerProtocol() throws Exception {
        var token = UUID.randomUUID().toString();
        var actor = mock(User.class);
        when(actor.isEnabled()).thenReturn(true);
        when(sessions.authenticateSession(token)).thenReturn(new AuthQueryUseCase.AuthenticatedSession(actor, null));

        mvc.perform(get("/").header(VERSION_HEADER, "2"))
                .andExpect(status().isOk()).andExpect(header().doesNotExist(VERSION_HEADER));
        mvc.perform(post("/internal/worker/unmapped").header(VERSION_HEADER, "2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound()).andExpect(header().doesNotExist(VERSION_HEADER));
        mvc.perform(options("/internal/worker/runs/" + UUID.randomUUID() + "/tree").header(VERSION_HEADER, "2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.ALLOW, "POST,OPTIONS"))
                .andExpect(header().doesNotExist(VERSION_HEADER));
    }
}
