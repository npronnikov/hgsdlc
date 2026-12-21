package ru.hgd.sdlc.adapters.http.useractivity;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.firewall.RequestRejectedException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RequestRejectedRecorderTest {

    private final AccessDeniedRecorder accessDenied = mock(AccessDeniedRecorder.class);

    @Test
    void rejectionIsJournaledWithTheStatusTheClientGets() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/users/../admin/users");
        RequestRejectedException rejection = new RequestRejectedException(
                "The request was rejected because the URL contained a potentially malicious String \"../\"");

        new RequestRejectedRecorder(accessDenied).handle(request, new MockHttpServletResponse(), rejection);

        ArgumentCaptor<Integer> status = ArgumentCaptor.forClass(Integer.class);
        verify(accessDenied).recordRejected(same(request), status.capture(), eq(rejection.getMessage()));
        assertThat(status.getValue()).isEqualTo(400);
    }

    @Test
    void rejectedAnswerCarriesTheRequestIdOfTheJournalEvent() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/users/../admin/users");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new RequestRejectedRecorder(accessDenied).handle(request, response, new RequestRejectedException("rejected"));

        // экран срабатывает до перехватчика MVC: клиент узнаёт идентификатор, под которым отказ записан
        assertThat(response.getHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER))
                .isEqualTo(ServletRequestContextAdapter.requestId(request)).isNotBlank();
    }

    @Test
    void missingJournalLeavesTheResponseToTheNextHandler() {
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatCode(() -> new RequestRejectedRecorder(null).handle(new MockHttpServletRequest("GET", "/api/admin/../x"),
                response, new RequestRejectedException("rejected"))).doesNotThrowAnyException();
        assertThat(response.getStatus()).isEqualTo(200);
    }
}
