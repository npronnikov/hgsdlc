package ru.hgd.sdlc.adapters.http.useractivity;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.firewall.RequestRejectedException;
import ru.hgd.sdlc.adapters.http.auth.AuthEventCoalescer;
import ru.hgd.sdlc.adapters.http.auth.CredentialIdentifier;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequestRejectedRecorderTest {

    private final AccessDeniedRecorder accessDenied = mock(AccessDeniedRecorder.class);

    @Test
    void rejectionIsJournaledWithTheStatusTheClientGets() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/users/../admin/users");
        RequestRejectedException rejection = new RequestRejectedException(
                "The request was rejected because the URL contained a potentially malicious String \"../\"");

        new RequestRejectedRecorder(accessDenied).handle(request, new MockHttpServletResponse(), rejection);

        ArgumentCaptor<Integer> status = ArgumentCaptor.forClass(Integer.class);
        verify(accessDenied).recordRejected(same(request), status.capture());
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

    // запрос нёс действующую сессию: отказ экрана записан на её владельца
    @Test
    void rejectionWithAValidSessionIsJournaledAgainstTheSessionOwner() throws Exception {
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        ServletRequestContextAdapter contextAdapter = mock(ServletRequestContextAdapter.class);
        CredentialIdentifier identifier = mock(CredentialIdentifier.class);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/users;x=1");
        request.addHeader("Authorization", "Bearer session-token");
        when(contextAdapter.of(request, 400)).thenReturn(
                new ActivityRequestContext("203.0.113.5", "UA", "GET", "/api/admin/users;x=1", "r-1", 400));
        when(identifier.identify(request)).thenReturn(java.util.Optional.of(
                new CredentialIdentifier.Identified("admin", "Admin", "session-1", "session", null)));
        AccessDeniedRecorder accessDenied = new AccessDeniedRecorder(recorder,
                new DefaultActivityDetailsSanitizer(new com.fasterxml.jackson.databind.ObjectMapper()), contextAdapter,
                new AuthEventCoalescer(60, recorder::record), identifier);

        new RequestRejectedRecorder(accessDenied).handle(request, new MockHttpServletResponse(),
                new RequestRejectedException("The request was rejected because the URL contained a potentially malicious String \";\""));

        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(event.capture());
        assertThat(event.getValue().getUserId()).isEqualTo("admin");
        assertThat(event.getValue().getErrorCode()).isEqualTo("request_rejected");
        assertThat(event.getValue().getDetails()).containsEntry("identified_after_rejection", true);
        assertThat(event.getValue().getContext().sessionId()).isEqualTo("session-1");
        assertThat(event.getValue().getContext().authMethod()).isEqualTo("session");
        assertThat(event.getValue().toString()).doesNotContain("session-token");
    }

    // без действующего входа отказ анонимен — как прежде
    @Test
    void rejectionWithoutAValidSessionStaysAnonymous() {
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        ServletRequestContextAdapter contextAdapter = mock(ServletRequestContextAdapter.class);
        CredentialIdentifier identifier = mock(CredentialIdentifier.class);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/users;x=1");
        request.addHeader("Authorization", "Bearer forged");
        when(contextAdapter.of(request, 400)).thenReturn(
                new ActivityRequestContext("203.0.113.5", "UA", "GET", "/api/admin/users;x=1", "r-1", 400));
        when(identifier.identify(request)).thenReturn(java.util.Optional.empty());
        AccessDeniedRecorder accessDenied = new AccessDeniedRecorder(recorder,
                new DefaultActivityDetailsSanitizer(new com.fasterxml.jackson.databind.ObjectMapper()), contextAdapter,
                new AuthEventCoalescer(60, recorder::record), identifier);

        new RequestRejectedRecorder(accessDenied).handle(request, new MockHttpServletResponse(), new RequestRejectedException("rejected"));

        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(event.capture());
        assertThat(event.getValue().getUserId()).isEqualTo("anonymous");
        assertThat(event.getValue().getDetails()).doesNotContainKey("identified_after_rejection");
    }

    @Test
    void missingJournalLeavesTheResponseToTheNextHandler() {
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatCode(() -> new RequestRejectedRecorder(null).handle(new MockHttpServletRequest("GET", "/api/admin/../x"),
                response, new RequestRejectedException("rejected"))).doesNotThrowAnyException();
        assertThat(response.getStatus()).isEqualTo(200);
    }
}
