package ru.hgd.sdlc.adapters.http.auth;

import ru.hgd.sdlc.adapters.http.auth.AuditorScopeFilter;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.adapters.http.auth.JsonAuthErrorHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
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
    void roleDeniedByTheSecurityChainIsJournaledWithAStableReason() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), accessDenied)
                .handle(new MockHttpServletRequest("DELETE", "/api/admin/users/1"), response,
                        new AccessDeniedException("Not allowed"));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("Access Denied");
        verify(accessDenied).recordDenied(any(), eq(403), eq("Access denied"), isNull());
    }

    @Test
    void ruleOfTheAddressNamesTheRoleItRequires() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest externalApi = new MockHttpServletRequest("POST", "/api/external/v1/runs/launch");

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), accessDenied)
                .handle(externalApi, response, new AccessDeniedException("Access Denied"));

        // матчитер не сообщает, какое правило отказало: оно известно по адресу запроса
        verify(accessDenied).recordDenied(eq(externalApi), eq(403), eq("Access denied: an API key is required"),
                eq("API_KEY"));
        assertThat(response.getHeader("X-Request-Id")).isNotBlank();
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
    void unauthorizedAnswerCarriesTheRequestIdOfTheEventsOfThisRequest() throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), accessDenied)
                .commence(request, response, null);

        // ответ 401 пишется здесь, минуя перехватчик MVC: идентификатор — тот же, что у события истёкшей сессии
        assertThat(response.getHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER))
                .isEqualTo(ServletRequestContextAdapter.requestId(request)).isNotBlank();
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
        // проверка знает лишь то, что аудитора не пускает его роль: открыто любой другой
        verify(accessDenied).recordDenied(eq(request), eq(403), eq("Auditor access is limited to the user activity journal"),
                eq(ru.hgd.sdlc.application.authz.IdentityAuthorization.ANY_ROLE_BUT_AUDITOR));
        assertThat(response.getHeader("X-Request-Id")).isNotBlank();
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
        verify(accessDenied, never()).recordDenied(any(), anyInt(), any(String.class), any());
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
