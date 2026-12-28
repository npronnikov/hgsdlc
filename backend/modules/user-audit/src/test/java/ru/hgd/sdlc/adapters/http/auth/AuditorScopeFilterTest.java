package ru.hgd.sdlc.adapters.http.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Область аудитора решается по пути, каким его видит маршрутизация, — декодированному: запрос с
 * закодированным префиксом ({@code /%61pi/…}) маршрутизируется в тот же обработчик, что и {@code /api/…}.
 * Выход за пределы области — ответ 403 и событие журнала действий.
 */
class AuditorScopeFilterTest {

    private final AccessDeniedRecorder accessDenied = mock(AccessDeniedRecorder.class);

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void scopeIsDecidedOnThePathTheRouterSees() {
        // путь пришёл закодированным, контейнер декодировал его при выборе сервлета
        assertThat(allowed("/%61pi/settings/runtime", "/api/settings/runtime")).isFalse();
        assertThat(allowed("/a%70i/settings/scm-providers", "/api/settings/scm-providers")).isFalse();
        assertThat(allowed("/%61%70%69/admin/users", "/api/admin/users")).isFalse();
        assertThat(allowed("/%61pi/app-logs/stream", "/api/app-logs/stream")).isFalse();
        // закодированный префикс разрешённого раздела — всё равно разрешённый раздел
        assertThat(allowed("/%61pi/user-activity", "/api/user-activity")).isTrue();
        assertThat(allowed("/%61pi/auth/me", "/api/auth/me")).isTrue();
    }

    @Test
    void allowedAreExactlyTheJournalAndTheLoginEndpoints() {
        assertThat(allowed("/api/user-activity", "/api/user-activity")).isTrue();
        assertThat(allowed("/api/user-activity/export", "/api/user-activity/export")).isTrue();
        assertThat(allowed("/api/user-activity/", "/api/user-activity/")).isTrue();
        assertThat(allowed("/api/auth/login", "/api/auth/login")).isTrue();
        assertThat(allowed("/api/auth/me", "/api/auth/me")).isTrue();
        // сосед с тем же началом имени — не журнал
        assertThat(allowed("/api/user-activity-settings", "/api/user-activity-settings")).isFalse();
        assertThat(allowed("/api/authx", "/api/authx")).isFalse();
        assertThat(allowed("/api", "/api")).isFalse();
        assertThat(allowed("/api/settings/runtime", "/api/settings/runtime")).isFalse();
        // вне API — статика интерфейса
        assertThat(allowed("/", "/")).isTrue();
        assertThat(allowed("/assets/app.js", "/assets/app.js")).isTrue();
    }

    @Test
    void contextPathAndPathParametersAreNotPartOfTheDecision() {
        // префикс контекста в пути сервлета уже отсутствует, параметры пути убирает контейнер
        MockHttpServletRequest prefixed = new MockHttpServletRequest("GET", "/hgsdlc/%61pi/settings/runtime");
        prefixed.setContextPath("/hgsdlc");
        prefixed.setServletPath("/api/settings/runtime");
        assertThat(AuditorScopeFilter.isAllowed(prefixed)).isFalse();

        MockHttpServletRequest journal = new MockHttpServletRequest("GET", "/api/user-activity;x=1");
        journal.setServletPath("/api/user-activity");
        assertThat(AuditorScopeFilter.isAllowed(journal)).isTrue();
    }

    @Test
    void withoutAServletPathTheUriIsDecodedHere() {
        // тестовый запрос и отображение «/*»: путь сервлета пуст, путь берётся из адреса — декодированный
        assertThat(allowed("/%61pi/settings/runtime", "")).isFalse();
        assertThat(allowed("/%61pi/user-activity", "")).isTrue();
        assertThat(allowed("/api/user-activity;x=1", "")).isTrue();
        assertThat(allowed("/api/settings/runtime;a=b", "")).isFalse();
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

    private static boolean allowed(String requestUri, String servletPath) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", requestUri);
        if (!servletPath.isEmpty()) {
            request.setServletPath(servletPath);
        }
        return AuditorScopeFilter.isAllowed(request);
    }

    private static void login(GlobalRole role) {
        User user = User.builder().id(UUID.randomUUID()).username("u").globalRole(role).build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, java.util.List.of()));
    }
}
