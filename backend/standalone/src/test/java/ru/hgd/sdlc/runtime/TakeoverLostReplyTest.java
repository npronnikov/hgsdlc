package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.TakeoverCompletionMode;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerTakeover;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.service.TakeoverReplyRecovery;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

class TakeoverLostReplyTest {
    private static final String AUTHORIZATION = "Bearer takeover-test";
    private static final String CALLER = "operator";
    private final ObjectMapper json = new ObjectMapper();

    @ParameterizedTest
    @CsvSource({"start, exact", "return, exact", "approve, exact", "approve, progressed", "start, absent", "start, actor",
            "start, request", "start, stale", "start, stale_prior", "return, session", "return, mode", "return, actor",
            "return, request", "approve, stopped", "approve, cancelled"})
    void lostReplyReturnsOnlyTheCallersCommittedTransition(String action, String observation) throws Exception {
        var authorization = mock(AuthorizationService.class);
        var owner = mock(RunOwnerTakeover.class);
        var commands = new RuntimeCommandService(null, null, null, null, null, null, null, authorization, null);
        ReflectionTestUtils.invokeMethod(commands, "configureOwnerTakeover", owner,
                new TakeoverReplyRecovery(authorization, new JsonPayloads(json)));
        var caller = mock(User.class);
        when(caller.getUsername()).thenReturn(CALLER);
        var gateId = UUID.randomUUID();
        var runId = UUID.randomUUID();
        String session = UUID.randomUUID().toString();
        boolean start = "start".equals(action);
        var mode = "approve".equals(action) ? TakeoverCompletionMode.APPROVE_AND_CONTINUE : TakeoverCompletionMode.RETURN_TO_GATE;
        var origin = GateStatus.AWAITING_ASSIGNEE_DECISION;
        long expectedVersion = 3;
        var before = GateInstanceEntity.builder().id(gateId).runId(runId)
                .resourceVersion("stale_prior".equals(observation) ? expectedVersion + 1 : expectedVersion)
                .status(start ? origin : GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson(json.writeValueAsString(Map.of("takeover_session_id", session,
                        "takeover", Map.of("origin_approval_phase", origin.name())))).build();
        var committedStatus = start ? GateStatus.TAKEOVER_IN_PROGRESS : mode.approvesGate() ? GateStatus.APPROVED : origin;
        var committedRunStatus = start ? RunStatus.HUMAN_TAKEOVER : mode.approvesGate() ? RunStatus.QUEUED : RunStatus.WAITING_GATE;
        var unavailable = new RunWorkerUnavailableException("Worker reply did not arrive");
        var gate = new AtomicReference<>(before);
        when(authorization.requireGateRespond(gateId, caller)).thenAnswer(call -> gate.get());
        RunStatus currentRunStatus = switch (observation) {
            case "stopped" -> RunStatus.STOPPING;
            case "cancelled" -> RunStatus.CANCELLED;
            case "progressed" -> RunStatus.RUNNING;
            default -> committedRunStatus;
        };
        when(authorization.requireRunView(runId, caller)).thenReturn(RunEntity.builder().id(runId).status(currentRunStatus).build());
        org.mockito.stubbing.Answer<TakeoverResult> loseReply = call -> {
            String requestId = json.valueToTree(call.getArgument(2)).path("ownerRequestId").asText();
            String committedRequest = "request".equals(observation) ? UUID.randomUUID().toString() : requestId;
            String committedActor = "actor".equals(observation) ? "someone-else" : CALLER;
            var state = new LinkedHashMap<String, Object>();
            state.put("takeover", Map.of("origin_approval_phase", origin.name()));
            if (start) {
                state.put("takeover_session_id", committedRequest);
                state.put("takeover_started_by", committedActor);
            } else {
                state.put("takeover_session_id", "session".equals(observation) ? UUID.randomUUID().toString() : session);
                state.put("takeover_completion_request_id", committedRequest);
                state.put("takeover_completed_by", committedActor);
                state.put("takeover_completion_mode", "mode".equals(observation) ? "approve_and_continue" : mode.apiValue());
            }
            if (!"absent".equals(observation)) {
                gate.set(GateInstanceEntity.builder().id(gateId).runId(runId).status(committedStatus)
                        .resourceVersion(expectedVersion + ("stale".equals(observation) ? 2 : 1))
                        .payloadJson(json.writeValueAsString(state)).build());
            }
            throw unavailable;
        };
        Supplier<TakeoverResult> submit;
        if (start) {
            when(owner.startTakeover(eq(runId), eq(gateId), any(), eq(AUTHORIZATION))).thenAnswer(loseReply);
            submit = () -> commands.startTakeover(gateId, new StartTakeoverCommand(expectedVersion, null, "local"), caller, AUTHORIZATION);
        } else {
            when(owner.completeTakeover(eq(runId), eq(gateId), any(), eq(AUTHORIZATION))).thenAnswer(loseReply);
            submit = () -> commands.completeTakeover(gateId,
                    new CompleteTakeoverCommand(expectedVersion, null, null, true, mode), caller, AUTHORIZATION);
        }
        if ("exact".equals(observation) || "progressed".equals(observation)) {
            var result = submit.get();
            assertEquals(new TakeoverResult(gateId, committedStatus, expectedVersion + 1, committedRunStatus), result);
        } else {
            assertSame(unavailable, assertThrows(RunWorkerUnavailableException.class, submit::get));
        }
        assertEquals(1, mockingDetails(owner).getInvocations().size());
    }
}
