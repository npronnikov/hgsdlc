package ru.hgd.sdlc.adapters.http.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityResolver;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.http.useractivity.AppLogStreamAccessFilter;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class AppLogStreamAccessFilterTest {

    private static final ForbiddenException DENIED =
            new ForbiddenException("Application logs require platform operator access", "ADMIN, FLOW_CONFIGURATOR");

    private final AuthorizationService authorization = mock(AuthorizationService.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final AccessDeniedRecorder accessDenied = new AccessDeniedRecorder(recorder,
            new DefaultActivityDetailsSanitizer(new ObjectMapper()), new ServletRequestContextAdapter(new AuditUserActivityProperties()),
            mock(ActivityEntityResolver.class));
    private final AppLogStreamAccessFilter filter = new AppLogStreamAccessFilter(authorization, accessDenied);
    private final AtomicInteger chainCalls = new AtomicInteger();

    @BeforeEach
    void authenticate() {
        User user = User.builder().id(UUID.randomUUID()).username("alice").displayName("Alice A.")
                .enabled(true).globalRole(GlobalRole.ADMIN).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                user, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void operatorPassesThroughAndTheRequestStaysFreeForTheOrdinaryCapture() throws Exception {
        MockHttpServletRequest request = request();

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> chainCalls.incrementAndGet());

        assertThat(chainCalls.get()).isEqualTo(1);
        verify(recorder, never()).recordAfterRequest(any());
        // запрос не занят: отказ, который увидит перехватчик, запишется как обычно
        accessDenied.recordDenied(request, 403, "other route");
        assertThat(recorded(1).get(0).getDetails()).containsEntry("reason", "other route");
    }

    @Test
    void denialIsRecordedOnceWithTheStatusTheClientGot() throws Exception {
        doThrow(DENIED).when(authorization).requireLogsView(any());
        MockHttpServletRequest intercepted = request();
        MockHttpServletResponse forbidden = new MockHttpServletResponse();

        filter.doFilter(intercepted, forbidden, (req, res) -> {
            chainCalls.incrementAndGet();
            forbidden.setStatus(403);
            // отказ видит и перехватчик: второй записи быть не должно
            accessDenied.recordDenied(intercepted, 403, DENIED);
        });
        filter.doFilter(request(), answered(500), (req, res) -> chainCalls.incrementAndGet());
        filter.doFilter(request(), answered(200), (req, res) -> chainCalls.incrementAndGet());

        assertThat(chainCalls.get()).isEqualTo(3);
        List<UserActivityRecord> events = recorded(2);
        assertThat(events.get(0).getAction()).isEqualTo("app_logs.stream.get");
        assertThat(events.get(0).getUserId()).isEqualTo("alice");
        assertThat(events.get(0).getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(events.get(0).getErrorMessage()).isEqualTo("Application logs require platform operator access");
        assertThat(events.get(0).getDetails()).containsEntry("resource", AppLogStreamAccessFilter.STREAM_PATH)
                .containsEntry("required_role", "ADMIN, FLOW_CONFIGURATOR");
        assertThat(events.get(0).getContext().statusCode()).isEqualTo(403);
        // строка говорит то же, что получил клиент
        assertThat(events.get(1).getContext().statusCode()).isEqualTo(500);
    }

    @Test
    void exceptionLeftToTheContainerIsJournaledAsTheServerErrorTheClientWillGet() {
        doThrow(DENIED).when(authorization).requireLogsView(any());

        MockHttpServletResponse committedLater = new MockHttpServletResponse();
        assertThatThrownBy(() -> filter.doFilter(request(), committedLater, (req, res) -> {
            committedLater.setStatus(403);
            throw new ServletException("unhandled", DENIED);
        })).isInstanceOf(ServletException.class);

        assertThat(recorded(1).get(0).getContext().statusCode()).isEqualTo(500);
    }

    @Test
    void requestOfAnotherRouteIsNotTouched() throws Exception {
        MockHttpServletRequest other = request();
        other.setRequestURI("/api/projects");

        filter.doFilter(other, new MockHttpServletResponse(), (req, res) -> chainCalls.incrementAndGet());

        assertThat(chainCalls.get()).isEqualTo(1);
        verifyNoInteractions(authorization);
        verify(recorder, never()).recordAfterRequest(any());
    }

    private static MockHttpServletResponse answered(int status) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(status);
        return response;
    }

    private static MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", AppLogStreamAccessFilter.STREAM_PATH);
        request.setRemoteAddr("203.0.113.42");
        return request;
    }

    private List<UserActivityRecord> recorded(int times) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(times)).recordAfterRequest(captor.capture());
        return captor.getAllValues();
    }
}
