package ru.hgd.sdlc.application.assistant.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantTurns;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnHistory;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnAuthorization;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Ответ, взятый из сохранённого хода, — повтор: журнал не записывает его как новое обращение к ассистенту. */
class AssistantTurnExecutionReplayTest {

    private static final UUID CONVERSATION = UUID.randomUUID();
    private static final String KEY = "7f000000-0000-4000-8000-000000000001";

    private final AssistantAcpPort acp = mock(AssistantAcpPort.class);
    private final AssistantTurnHistory history = mock(AssistantTurnHistory.class);
    private final ActivityRequestContextPort requestContext = mock(ActivityRequestContextPort.class);
    private final User user = User.builder().id(UUID.randomUUID()).build();
    private final AssistantTurnExecution turns = new AssistantTurnExecution(acp, history,
            mock(AssistantStreamHandler.class), mock(AssistantTurnAuthorization.class), null);

    AssistantTurnExecutionReplayTest() {
        ReflectionTestUtils.setField(turns, "requestContext", requestContext);
    }

    @BeforeEach
    void storedReply() {
        when(history.findIdempotentReply(eq(CONVERSATION), eq(KEY))).thenReturn(Optional.of("cached reply"));
    }

    @Test
    void chatRepeatedWithTheSameKeyAnswersFromTheStoreAndIsMarkedAsReplayed() {
        AssistantTurns.Reply reply = turns.chat(CONVERSATION, new ChatContext("hello", null, List.of()), KEY, user);

        assertThat(reply.reply()).isEqualTo("cached reply");
        verify(requestContext).markReplayed();
        verifyNoInteractions(acp);
    }

    @Test
    void streamRepeatedWithTheSameKeyIsMarkedAsReplayed() {
        AssistantTurns.Stream stream = turns.stream(CONVERSATION, new ChatContext("hello", null, List.of()), KEY, user);

        assertThat(stream).isNotNull();
        verify(requestContext).markReplayed();
        verifyNoInteractions(acp);
    }

    @Test
    void turnThatRunsIsNotMarkedAsReplayed() {
        when(history.findIdempotentReply(eq(CONVERSATION), eq(KEY))).thenReturn(Optional.empty());
        when(acp.tryAcquireUserTurn(anyString())).thenReturn(false);

        assertThatThrownBy(() -> turns.chat(CONVERSATION, new ChatContext("hello", null, List.of()), KEY, user))
                .isInstanceOf(AcpRuntimeException.class);
        verify(requestContext, never()).markReplayed();
    }
}
