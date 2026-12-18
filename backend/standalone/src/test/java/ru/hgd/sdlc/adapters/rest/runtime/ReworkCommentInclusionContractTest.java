package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.execution.command.StartGateReviewCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.port.in.GateCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.GateCommandStatusUseCase;
import ru.hgd.sdlc.application.execution.port.in.GateReadViews;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ReworkCommentInclusionContractTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void directRestMarkerMapsToCommandAndAbsentFlagRemainsNull() throws Exception {
        var selected = mapper.readValue("""
                {"expected_gate_version":3,"instruction":"selected","keep_changes":true,
                 "session_policy":"new_session","review_comments_included":true}
                """, GateCommandController.ReworkRequest.class);
        var omitted = mapper.readValue("""
                {"expected_gate_version":3,"instruction":"legacy","keep_changes":true,"session_policy":"new_session"}
                """, GateCommandController.ReworkRequest.class);
        UUID gateId = UUID.randomUUID();
        User actor = User.builder().id(UUID.randomUUID()).username("owner").build();
        String key = UUID.randomUUID().toString();
        String omittedKey = UUID.randomUUID().toString();
        var admission = mock(GateCommandUseCase.class);
        when(admission.requireDecisionAccess(gateId, actor)).thenReturn(GateKind.HUMAN_APPROVAL);
        var accepted = new AcceptedGateReply(gateId, UUID.randomUUID(), UUID.randomUUID(), "accepted", 4,
                "queued", "on_rework");
        when(admission.acceptRework(eq(gateId), eq(GateKind.HUMAN_APPROVAL), any(), anyString(), same(actor)))
                .thenReturn(new OperationGateway.Response<>(202, accepted));
        var controller = new GateCommandController(admission, mock(AuthorizationService.class),
                mock(GateCommandStatusUseCase.class), mock(GateReadViews.class), mapper);
        var selectedReply = controller.requestRework(gateId, selected, key, actor);
        var omittedReply = controller.requestRework(gateId, omitted, omittedKey, actor);
        assertEquals(202, selectedReply.getStatusCode().value());
        assertEquals(202, omittedReply.getStatusCode().value());
        assertEquals(accepted, selectedReply.getBody());
        assertEquals(accepted, omittedReply.getBody());
        var command = ArgumentCaptor.forClass(ReworkGateCommand.class);
        verify(admission).acceptRework(eq(gateId), eq(GateKind.HUMAN_APPROVAL), command.capture(), eq(key), same(actor));
        assertEquals(Boolean.TRUE, command.getValue().reviewCommentsIncluded());
        verify(admission).acceptRework(eq(gateId), eq(GateKind.HUMAN_APPROVAL), command.capture(), eq(omittedKey), same(actor));
        assertNull(command.getValue().reviewCommentsIncluded());
    }

    @Test
    void reviewStartNestedMarkerMapsToEffectiveCommand() throws Exception {
        UUID key = UUID.randomUUID();
        var request = mapper.readValue("""
                {"expected_gate_version":3,"initial_verdict":"REWORK","comment":"outer",
                 "rework":{"instruction":"selected","keep_changes":true,"session_policy":"new_session",
                   "review_comments_included":true},"client_request_id":"%s"}
                """.formatted(key), GateReviewController.StartRequest.class);
        var reviews = mock(ExecutionGateReviewUseCase.class);
        var controller = new GateReviewController(reviews, mock(GateReviewRestMapper.class));
        UUID gateId = UUID.randomUUID();
        User actor = User.builder().id(UUID.randomUUID()).username("owner").build();
        controller.start(gateId, request, key.toString(), actor);
        var command = ArgumentCaptor.forClass(StartGateReviewCommand.class);
        verify(reviews).startReview(eq(gateId), command.capture(), same(actor));
        assertEquals(Boolean.TRUE, command.getValue().rework().reviewCommentsIncluded());
    }
}
