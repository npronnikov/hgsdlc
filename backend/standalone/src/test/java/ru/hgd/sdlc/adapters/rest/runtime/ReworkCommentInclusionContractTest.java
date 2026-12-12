package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.execution.command.StartGateReviewCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ReworkCommentInclusionContractTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void directRestMarkerMapsToCommandAndAbsentFlagRemainsLegacy() throws Exception {
        var rest = new RuntimeRestMapper(mapper);
        var selected = mapper.readValue("""
                {"expected_gate_version":3,"instruction":"selected","keep_changes":true,
                 "session_policy":"new_session","review_comments_included":true}
                """, LegacyRuntimeController.GateReworkRequest.class);
        assertEquals(Boolean.TRUE, rest.toReworkGateCommand(selected).reviewCommentsIncluded());
        var legacy = mapper.readValue("""
                {"expected_gate_version":3,"instruction":"legacy","keep_changes":true,"session_policy":"new_session"}
                """, LegacyRuntimeController.GateReworkRequest.class);
        assertNull(rest.toReworkGateCommand(legacy).reviewCommentsIncluded());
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
