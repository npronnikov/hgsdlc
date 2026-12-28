package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Токен сессии, который приложение не признало, — неудачный вход в журнале: неизвестный токен и токен
 * отключённой учётной записи; ответ 401 прежний. Истёкшая сессия записывается своим событием.
 */
class TokenAuthFilterJournalTest {

    private static final String ME = "/api/auth/me";
    private static final UUID SESSION = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final AuthQueryUseCase sessions = mock(AuthQueryUseCase.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final AuthJournal journal = new AuthJournal(recorder, new ServletRequestContextAdapter(new AuditUserActivityProperties()),
            new AuthEventCoalescer(60, recorder::record));
    private final TokenAuthFilter filter = new TokenAuthFilter(sessions, journal);

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void unknownTokenIsJournaledAsARejectedSessionWithoutTheToken() throws Exception {
        String token = "4e1e8654-3805-4397-b88d-dc250a894dbf";

        assertThat(run("Bearer " + token)).isEqualTo(401);

        UserActivityRecord event = recorded(1).getFirst();
        assertThat(event.getType()).isEqualTo(UserActivityType.LOGIN_FAILED);
        assertThat(event.getAction()).isEqualTo("auth.session.rejected");
        assertThat(event.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getDisplayName()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getAuthMethod()).isEqualTo("session");
        assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(event.getErrorCode()).isEqualTo("unknown_session_token");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getContext().statusCode()).isEqualTo(401);
        assertThat(event.getContext().httpPath()).isEqualTo(ME);
        assertThat(event.getDetails()).containsEntry("reason", "unknown_session_token")
                .containsEntry("token_fingerprint", CredentialFingerprint.token(token));
        assertThat(String.valueOf(event.getDetails().get("token_fingerprint"))).hasSize(16).matches("[0-9a-f]{16}");
        assertThat(event.toString()).doesNotContain(token);
        // вход в контекст не установлен
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void secondUnknownTokenFromTheSameAddressIsCounted() throws Exception {
        run("Bearer 4e1e8654-3805-4397-b88d-dc250a894dbf");
        run("Bearer 00000000-0000-0000-0000-000000000001");
        run("Bearer 00000000-0000-0000-0000-000000000002");

        // окно — на адрес: токены может быть сколько угодно, строка одна
        verify(recorder, times(1)).record(any());
        journal.flush();
        List<UserActivityRecord> events = recorded(2);
        assertThat(events.get(1).getCoalesceCount()).isEqualTo(2);
        assertThat(events.stream().mapToInt(UserActivityRecord::getCoalesceCount).sum()).isEqualTo(3);
    }

    @Test
    void tokenOfADisabledAccountNamesTheAccountAndTheSession() throws Exception {
        User disabled = User.builder().id(UUID.randomUUID()).username("carol").displayName("Carol")
                .globalRole(GlobalRole.ADMIN).enabled(false).createdAt(Instant.now()).build();
        when(sessions.authenticateSession("token")).thenReturn(new AuthQueryUseCase.AuthenticatedSession(disabled, SESSION));

        assertThat(run("Bearer token")).isEqualTo(401);

        UserActivityRecord event = recorded(1).getFirst();
        assertThat(event.getAction()).isEqualTo("auth.session.rejected");
        // чей отозванный доступ ещё пытаются использовать — видно из события
        assertThat(event.getUserId()).isEqualTo("carol");
        assertThat(event.getDisplayName()).isEqualTo("Carol");
        assertThat(event.getErrorCode()).isEqualTo("account_disabled");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getDetails()).containsEntry("reason", "account_disabled").containsEntry("session_id", SESSION.toString());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void apiKeyInTheBearerSchemeIsNotAnUnknownSessionToken() throws Exception {
        // значение с приставкой ключа сессией быть не может: его событие пишет фильтр ключей, здесь — ни строки
        assertThat(run("Bearer " + "hgd_" + "0123456789abcdef" + "secret")).isEqualTo(401);

        verifyNoInteractions(recorder);
    }

    // путь запроса задаёт клиент: по префиксу служебных вызовов подбор токена оставлял бы без следа,
    // поэтому отвергнутый токен на этом пути записывается, как всякий иной
    @Test
    void rejectedTokenOfAServiceCallOfTheWorkerNodeIsJournaledLikeAnyOtherRejection() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/worker/runs/"
                + UUID.randomUUID() + "/wake");
        request.addHeader("Authorization", "Bearer unknown-service-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(401));

        assertThat(response.getStatus()).isEqualTo(401);
        // сам токен фильтр проверил — решение о запросе прежнее
        verify(sessions).authenticateSession("unknown-service-token");
        UserActivityRecord event = recorded(1).getFirst();
        assertThat(event.getType()).isEqualTo(UserActivityType.LOGIN_FAILED);
        assertThat(event.getErrorCode()).isEqualTo("unknown_session_token");
        assertThat(event.getContext().httpPath()).isEqualTo(request.getRequestURI());
    }

    // вход по токену провайдера выключен: JWT-подобный носитель проверить некому — предъявлен и отвергнут
    @Test
    void jwtShapedBearerIsARejectedProviderTokenWhileTheProviderLoginIsOff() throws Exception {
        String token = "eyJhbGciOiJSUzI1NiJ9." + "eyJzdWIiOiIxMjMifQ." + "sig-nature";

        assertThat(run("Bearer " + token)).isEqualTo(401);

        // сессией такой носитель не бывает — её и не искали
        verifyNoInteractions(sessions);
        UserActivityRecord event = recorded(1).getFirst();
        assertThat(event.getType()).isEqualTo(UserActivityType.LOGIN_FAILED);
        assertThat(event.getAction()).isEqualTo("auth.login");
        assertThat(event.getAuthMethod()).isEqualTo("oidc");
        assertThat(event.getErrorCode()).isEqualTo("provider_login_disabled");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getContext().statusCode()).isEqualTo(401);
        assertThat(event.getDetails()).containsEntry("reason", "provider_login_disabled")
                .containsEntry("token_fingerprint", CredentialFingerprint.token(token))
                .containsEntry("has_subject", true);
        assertThat(event.toString()).doesNotContain("eyJzdWIiOiIxMjMifQ").doesNotContain("sig-nature");
    }

    // вход по токену провайдера включён: JWT-подобный носитель разбирает его фильтр выше по цепочке — здесь ни строки
    @Test
    void jwtShapedBearerIsLeftToTheProviderFilterWhileTheProviderLoginIsOn() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", ME);
        request.addHeader("Authorization", "Bearer a.b.c");

        new TokenAuthFilter(sessions, journal, true).doFilter(request, response,
                (req, res) -> ((HttpServletResponse) res).setStatus(401));

        verifyNoInteractions(recorder, sessions);
    }

    @Test
    void validSessionIsNotJournaledAsARejection() throws Exception {
        when(sessions.authenticateSession("token")).thenReturn(new AuthQueryUseCase.AuthenticatedSession(
                User.builder().id(UUID.randomUUID()).username("alice").enabled(true).createdAt(Instant.now()).build(), SESSION));

        assertThat(run("Bearer token", 200)).isEqualTo(200);

        verifyNoInteractions(recorder);
    }

    @Test
    void requestWithoutABearerTokenIsNotJournaled() throws Exception {
        run(null);

        verifyNoInteractions(recorder, sessions);
    }

    @Test
    void filterWithoutAJournalLeavesNoTrace() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", ME);
        request.addHeader("Authorization", "Bearer unknown");

        new TokenAuthFilter(sessions).doFilter(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(401));

        assertThat(response.getStatus()).isEqualTo(401);
        verifyNoInteractions(recorder);
    }

    @Test
    void journalFailureDoesNotChangeTheAnswer() throws Exception {
        doThrow(new IllegalStateException("journal is down")).when(recorder).record(any());

        assertThat(run("Bearer unknown")).isEqualTo(401);
    }

    // при диспетчеризации ошибки фильтр проходит запрос ещё раз: отказ сессии записывается один раз
    @Test
    void rejectedSessionTokenIsJournaledOnceAcrossRequestAndErrorDispatches() throws Exception {
        String token = "4e1e8654-3805-4397-b88d-cd250a894dbf";

        runBothDispatches("Bearer " + token);
        journal.flush();

        verify(recorder, times(1)).record(any());
        assertThat(recorded(1).getFirst().getCoalesceCount()).isEqualTo(1);
    }

    // то же для токена провайдера при выключенном входе по нему
    @Test
    void rejectedProviderTokenIsJournaledOnceAcrossRequestAndErrorDispatches() throws Exception {
        runBothDispatches("Bearer " + "eyJhbGciOiJSUzI1NiJ9." + "eyJzdWIiOiIxMjMifQ." + "sig-nature");
        journal.flush();

        verify(recorder, times(1)).record(any());
        assertThat(recorded(1).getFirst().getCoalesceCount()).isEqualTo(1);
    }

    /** Цепочка за фильтром отвечает заданным кодом — до неё доходят и отклонённые запросы (401 пишет точка входа). */
    private int run(String authorization) throws Exception {
        return run(authorization, 401);
    }

    private int run(String authorization, int chainAnswer) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", ME);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        filter.doFilter(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(chainAnswer));
        return response.getStatus();
    }

    /** Запрос проходит фильтр дважды: обычная диспетчеризация и диспетчеризация ошибки того же запроса. */
    private void runBothDispatches(String authorization) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", ME);
        request.addHeader("Authorization", authorization);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(401));
        request.setDispatcherType(jakarta.servlet.DispatcherType.ERROR);
        filter.doFilter(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(401));
        assertThat(response.getStatus()).isEqualTo(401);
    }

    private List<UserActivityRecord> recorded(int count) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(count)).record(captor.capture());
        return captor.getAllValues();
    }
}
