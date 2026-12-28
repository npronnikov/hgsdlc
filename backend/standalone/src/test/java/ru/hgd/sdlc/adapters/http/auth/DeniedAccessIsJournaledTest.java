package ru.hgd.sdlc.adapters.http.auth;

import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.adapters.http.auth.JsonAuthErrorHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.io.IOException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** 403 вне контроллера: матчитер адресов оставляет след в журнале; отказ фильтра аудитора проверяет тест модуля журнала. */
class DeniedAccessIsJournaledTest {

    private final AccessDeniedRecorder accessDenied = mock(AccessDeniedRecorder.class);
    /** Слушатель порта цепочки — журнал без рекордера: отказы в доступе видны мок-рекордеру, остальное не пишется. */
    private final AuthenticationEvents denied = new AuthJournal(null, null, null, accessDenied, null);

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void roleDeniedByTheSecurityChainIsJournaledWithAStableReason() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), denied)
                .handle(new MockHttpServletRequest("DELETE", "/api/admin/users/1"), response,
                        new AccessDeniedException("Not allowed"));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("Access Denied");
        // текст отказа журнал не хранит: обработчик передаёт только роль, которой не хватило
        verify(accessDenied).recordDenied(any(), eq(403), isNull(), isNull());
    }

    @Test
    void ruleOfTheAddressNamesTheRoleItRequires() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest externalApi = new MockHttpServletRequest("POST", "/api/external/v1/runs/launch");

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), denied)
                .handle(externalApi, response, new AccessDeniedException("Access Denied"));

        // матчитер не сообщает, какое правило отказало: оно известно по адресу запроса
        verify(accessDenied).recordDenied(eq(externalApi), eq(403), isNull(), eq("API_KEY"));
        assertThat(response.getHeader("X-Request-Id")).isNotBlank();
    }

    // запрос без учётных данных: одно анонимное событие на адрес и маршрут за окно, с числом повторов
    @Test
    void anonymousRequestsToOneRouteAreJournaledAsOneCoalescedEvent() throws Exception {
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        JsonAuthErrorHandler handler = handler(recorder);

        for (int poll = 0; poll < 20; poll++) {
            handler.commence(new MockHttpServletRequest("GET", "/api/auth/me"), new MockHttpServletResponse(), null);
        }

        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(1)).record(event.capture());
        assertThat(event.getValue().getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(event.getValue().getAction()).isEqualTo("http.get");
        assertThat(event.getValue().getUserId()).isEqualTo("anonymous");
        assertThat(event.getValue().getErrorCode()).isEqualTo("unauthenticated");
        assertThat(event.getValue().getErrorMessage()).isNull();
        assertThat(event.getValue().getDetails()).containsEntry("resource", "/api/auth/me")
                .containsEntry("requests_in_window", 1);
        assertThat(event.getValue().getContext().statusCode()).isEqualTo(401);

        handlerJournal.flush();

        ArgumentCaptor<UserActivityRecord> repeats = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).record(repeats.capture());
        assertThat(repeats.getAllValues().get(1).getCoalesceCount()).isEqualTo(19);
        assertThat(repeats.getAllValues().get(1).getDetails()).containsEntry("repeats", true);
        // сумма событий сходится с числом запросов
        assertThat(repeats.getAllValues().stream().mapToInt(UserActivityRecord::getCoalesceCount).sum()).isEqualTo(20);
        // анонимный запрос — не отказ тому, кто вошёл
        verify(accessDenied, never()).recordDenied(any(), anyInt(), any(String.class), any());
    }

    @Test
    void anonymousEventsOfDifferentRoutesAreSeparate() throws Exception {
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        JsonAuthErrorHandler handler = handler(recorder);

        handler.commence(new MockHttpServletRequest("GET", "/api/auth/me"), new MockHttpServletResponse(), null);
        handler.commence(new MockHttpServletRequest("GET", "/api/projects"), new MockHttpServletResponse(), null);
        // идентификатор в пути не делает каждый запрос отдельным событием
        handler.commence(new MockHttpServletRequest("GET", "/api/runs/11111111-1111-1111-1111-111111111111/log"),
                new MockHttpServletResponse(), null);
        handler.commence(new MockHttpServletRequest("GET", "/api/runs/22222222-2222-2222-2222-222222222222/log"),
                new MockHttpServletResponse(), null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(3)).record(events.capture());
        assertThat(events.getAllValues()).extracting(event -> event.getContext().httpPath())
                .containsExactly("/api/auth/me", "/api/projects", "/api/runs/11111111-1111-1111-1111-111111111111/log");
    }

    // предъявленные учётные данные записывает фильтр аутентификации: второй строки об одном запросе не будет
    @Test
    void requestWithRejectedCredentialsLeavesNoAnonymousEvent() throws Exception {
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        JsonAuthErrorHandler handler = handler(recorder);
        MockHttpServletRequest withToken = new MockHttpServletRequest("GET", "/api/auth/me");
        withToken.addHeader("Authorization", "Bearer expired-session-token");

        handler.commence(withToken, new MockHttpServletResponse(), null);

        verify(recorder, never()).record(any());
    }

    // схему, которую приложение не разбирает, предъявить нельзя: такой запрос анонимен, как и запрос без заголовка
    @Test
    void credentialsInAnUnrecognizedSchemeAreAnAnonymousEvent() throws Exception {
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        JsonAuthErrorHandler handler = handler(recorder);
        MockHttpServletRequest basic = new MockHttpServletRequest("GET", "/api/auth/me");
        basic.addHeader("Authorization", "Basic dXNlcjpwYXNz");
        MockHttpServletRequest blank = new MockHttpServletRequest("GET", "/api/projects");
        blank.addHeader("Authorization", "   ");

        handler.commence(basic, new MockHttpServletResponse(), null);
        handler.commence(blank, new MockHttpServletResponse(), null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).record(events.capture());
        assertThat(events.getAllValues()).extracting(event -> event.getErrorCode()).containsOnly("unauthenticated");
        // значение заголовка в событии нет
        assertThat(events.getAllValues().toString()).doesNotContain("dXNlcjpwYXNz");
    }

    // путь служебного вызова задаёт клиент: анонимный запрос по нему записывается, как всякий иной, —
    // иначе обращение без учётных данных к внутренним маршрутам оставалось бы без следа
    @Test
    void anonymousServiceCallOfTheWorkerNodeIsAJournalEvent() throws Exception {
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        JsonAuthErrorHandler handler = handler(recorder);

        handler.commence(new MockHttpServletRequest("POST", "/internal/worker/runs/"
                + UUID.randomUUID() + "/wake"), new MockHttpServletResponse(), null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(1)).record(events.capture());
        assertThat(events.getValue().getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(events.getValue().getErrorCode()).isEqualTo("unauthenticated");
    }

    // маршрут, закрыт для всех: журнал прямо говорит, что никакой роли не хватило
    @Test
    void denyAllRouteNamesItselfInTheDenial() throws Exception {
        MockHttpServletRequest console = new MockHttpServletRequest("GET", "/h2-console/login.do");

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), denied)
                .handle(console, new MockHttpServletResponse(), new AccessDeniedException("Access Denied"));

        verify(accessDenied).recordDenied(eq(console), eq(403), isNull(), eq("none (deny-all route)"));
    }

    /** Обработчик с журналом запросов без входа; журнал доступен тесту, чтобы закрыть окна слияния. */
    private JsonAuthErrorHandler handler(UserActivityRecorder recorder) {
        AuthJournal journal = new AuthJournal(recorder, new ServletRequestContextAdapter(new AuditUserActivityProperties()),
                new AuthEventCoalescer(60, recorder::record), accessDenied, null);
        handlerJournal = journal;
        return new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), journal);
    }

    private AuthJournal handlerJournal;

    @Test
    void missingAuthenticationIsNotAJournalEvent() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), denied)
                .commence(new MockHttpServletRequest("GET", "/api/projects"), response, null);

        assertThat(response.getStatus()).isEqualTo(401);
        verify(accessDenied, never()).recordDenied(any(), anyInt(), (Throwable) isNull());
    }

    @Test
    void unauthorizedAnswerCarriesTheRequestIdOfTheEventsOfThisRequest() throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules(), denied)
                .commence(request, response, null);

        // ответ 401 пишется здесь, минуя перехватчик MVC: идентификатор — тот же, что у события истёкшей сессии
        assertThat(response.getHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER))
                .isEqualTo(ServletRequestContextAdapter.requestId(request)).isNotBlank();
    }
}
