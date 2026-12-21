package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.Valve;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Запрос, отклонённый контейнером до цепочки фильтров, виден только журналу доступа: valve пишет его в журнал действий. */
class ContainerRejectionJournalValveTest {

    private final AccessDeniedRecorder recorder = mock(AccessDeniedRecorder.class);
    private final ContainerRejectionJournalValve valve = new ContainerRejectionJournalValve(recorder);

    // клапан без async-поддержки отключил бы async у всего конвейера: потоковые ответы отвечали бы 500
    @Test
    void valveKeepsAsyncSupportForStreamingResponses() {
        assertThat(valve.isAsyncSupported()).isTrue();
    }

    @Test
    void requestTheContainerRejectedBeforeTheFiltersIsJournaled() throws Exception {
        Request request = request();
        Response response = mock(Response.class);
        when(response.getStatus()).thenReturn(400);

        valve.log(request, response, 1L);

        verify(recorder).recordRejected(request.getRequest(), 400, ContainerRejectionJournalValve.REASON);
    }

    @Test
    void requestThatReachedTheApplicationIsLeftToTheApplication() throws Exception {
        Request request = request();
        Response response = mock(Response.class);
        when(response.getStatus()).thenReturn(400);
        valve.setNext(mock(Valve.class));
        valve.invoke(request, response);

        valve.log(request, response, 1L);

        verifyNoInteractions(recorder);
    }

    @Test
    void answeredRequestIsNotAJournalMatter() throws Exception {
        Request request = request();
        Response response = mock(Response.class);
        when(response.getStatus()).thenReturn(200);

        valve.log(request, response, 1L);

        verify(recorder, never()).recordRejected(any(), org.mockito.ArgumentMatchers.anyInt(), any());
    }

    /** Запрос-заглушка, которая хранит атрибуты, как настоящий запрос контейнера. */
    private static Request request() {
        Request request = mock(Request.class);
        HttpServletRequest servletRequest = mock(HttpServletRequest.class);
        when(request.getRequest()).thenReturn(servletRequest);
        Map<String, Object> attributes = new HashMap<>();
        doAnswer(call -> {
            attributes.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(request).setAttribute(anyString(), any());
        when(request.getAttribute(anyString())).thenAnswer(call -> attributes.get(call.getArgument(0)));
        return request;
    }
}
