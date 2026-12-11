package ru.hgd.sdlc.adapters.rest.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import ru.hgd.sdlc.adapters.rest.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 403 вне контроллера: матчитер адресов и фильтр аудитора тоже оставляют след в журнале. */
class DeniedAccessIsJournaledTest {

    private final AccessDeniedRecorder accessDenied = mock(AccessDeniedRecorder.class);

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void roleDeniedByTheSecurityChainIsJournaledWithTheException() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), accessDenied)
                .handle(new MockHttpServletRequest("DELETE", "/api/admin/users/1"), response,
                        new AccessDeniedException("Not allowed"));

        assertThat(response.getStatus()).isEqualTo(403);
        verify(accessDenied).recordDenied(any(), eq(403), any(AccessDeniedException.class));
    }

    @Test
    void missingAuthenticationIsNotAJournalEvent() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), accessDenied)
                .commence(new MockHttpServletRequest("GET", "/api/projects"), response, null);

        assertThat(response.getStatus()).isEqualTo(401);
        verify(accessDenied, never()).recordDenied(any(), anyInt(), (Throwable) isNull());
    }

    @Test
    void auditorIsKeptToTheJournalAndTheAttemptIsJournaled() throws Exception {
        login(GlobalRole.AUDITOR);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/projects");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new AuditorScopeFilter(new ObjectMapper().findAndRegisterModules(), accessDenied)
                .doFilter(request, response, (servletRequest, servletResponse) -> {
                    throw new AssertionError("the request must not reach the chain");
                });

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("Auditor access is limited to the user activity journal");
        verify(accessDenied).recordDenied(eq(request), eq(403), eq("Auditor access is limited to the user activity journal"));
    }

    @Test
    void auditorReadsTheJournalWithoutAJournalEvent() throws Exception {
        login(GlobalRole.AUDITOR);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/user-activity");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] reached = new boolean[1];

        new AuditorScopeFilter(new ObjectMapper(), accessDenied)
                .doFilter(request, response, (servletRequest, servletResponse) -> reached[0] = true);

        assertThat(reached[0]).isTrue();
        verify(accessDenied, never()).recordDenied(any(), anyInt(), any(String.class));
    }

    @Test
    void auditorMayUseTheSameRoutesAsOtherUsersWhenTheyAreNotAnAuditor() throws Exception {
        login(GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/projects");
        boolean[] reached = new boolean[1];

        new AuditorScopeFilter(new ObjectMapper(), accessDenied)
                .doFilter(request, new MockHttpServletResponse(), (servletRequest, servletResponse) -> reached[0] = true);

        assertThat(reached[0]).isTrue();
    }

    private static void login(GlobalRole role) {
        User user = User.builder().id(UUID.randomUUID()).username("u").globalRole(role).build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, java.util.List.of()));
    }
}
