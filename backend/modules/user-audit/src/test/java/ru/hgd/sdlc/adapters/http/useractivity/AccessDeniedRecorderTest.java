package ru.hgd.sdlc.adapters.http.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import ru.hgd.sdlc.adapters.http.auth.AuthEventCoalescer;
import ru.hgd.sdlc.adapters.http.auth.CredentialIdentifier;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ForeignObjectDeniedException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AccessDeniedRecorderTest {

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ServletRequestContextAdapter contextAdapter = mock(ServletRequestContextAdapter.class);
    private final AccessDeniedRecorder accessDenied = new AccessDeniedRecorder(recorder,
            new DefaultActivityDetailsSanitizer(new ObjectMapper()), contextAdapter);

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void denialWithoutAKnownRouteKeepsTheRequestPathAndStoresNoReasonText() {
        login("auditor", GlobalRole.AUDITOR);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/projects");
        when(contextAdapter.of(request, 403)).thenReturn(new ActivityRequestContext("203.0.113.5", "UA", "GET", "/api/projects", "r-1", 403));

        accessDenied.recordDenied(request, 403, "Auditor access is limited to the user activity journal", null);

        UserActivityRecord record = captured();
        assertThat(record.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(record.getAction()).isEqualTo("http.get");
        assertThat(record.getUserId()).isEqualTo("auditor");
        assertThat(record.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(record.getErrorCode()).isEqualTo("access_denied");
        assertThat(record.getErrorMessage()).isNull();
        assertThat(record.getDetails()).containsEntry("resource", "/api/projects")
                .doesNotContainKey("reason");
        assertThat(record.getContext().statusCode()).isEqualTo(403);
    }

    @Test
    void failureToRecordARejectionLogsThePathMasked() {
        org.mockito.Mockito.doThrow(new IllegalStateException("journal down")).when(recorder).recordAfterRequest(any());
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(AccessDeniedRecorder.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            // токен в пути отклонённого запроса
            accessDenied.recordRejected(new MockHttpServletRequest("GET", "/api/settings/scm-providers/tok=opaque-canary-token"), 400);

            // журнал приложения получает путь с той же маскировкой, что и событие
            assertThat(appender.list).singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                    .contains("user_activity_request_rejected_record_failed").contains("[redacted]")
                    .doesNotContain("opaque-canary-token"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void denialOnReadsIsRecordedWithTheRouteEntityAndAStableCode() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET", "/api/projects/11111111-1111-1111-1111-111111111111/mcp-servers/7");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/projects/{projectId}/mcp-servers/{id}");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                java.util.Map.of("projectId", "11111111-1111-1111-1111-111111111111", "id", "7"));

        accessDenied.recordDenied(request, 403, new AccessDeniedException("Not a team member"));

        UserActivityRecord record = captured();
        assertThat(record.getAction()).isEqualTo("projects.mcp_servers.get");
        assertThat(record.getEntityType()).isEqualTo("mcp_server");
        assertThat(record.getEntityId()).isEqualTo("7");
        assertThat(record.getProjectId()).isEqualTo(UUID.fromString("11111111-1111-1111-1111-111111111111"));
        assertThat(record.getErrorCode()).isEqualTo("access_denied");
        assertThat(record.getDetails()).containsEntry("resource", "/api/projects/{projectId}/mcp-servers/{id}");
    }

    @Test
    void secretLookingReasonIsMaskedAndLongReasonIsCut() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/api/projects/1");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/projects/{id}");

        accessDenied.recordDenied(request, 403, "api_token=" + "x".repeat(700) + " Authorization: Bearer abc", "API_KEY");

        UserActivityRecord record = captured();
        assertThat(record.getErrorMessage()).isNull();
    }

    @Test
    void oneRequestLeavesOneDenialHoweverManyPointsSawIt() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/admin/users/1");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/admin/users/{userId}");

        accessDenied.recordDenied(request, 403, new AccessDeniedException("Access Denied"));
        accessDenied.recordDenied(request, 403, new AccessDeniedException("Access Denied"));

        verify(recorder).recordAfterRequest(any());
    }

    @Test
    void denialByRoleNamesTheRoleTheCheckRequired() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/admin/users/1");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/admin/users/{userId}");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, java.util.Map.of("userId", "1"));

        accessDenied.recordDenied(request, 403, new ForbiddenException("User management requires admin access", "ADMIN"));

        UserActivityRecord record = captured();
        assertThat(record.getDetails()).containsEntry("required_role", "ADMIN");
    }

    @Test
    void denialByTheAuditorFilterNamesEveryRoleButTheAuditor() {
        login("auditor", GlobalRole.AUDITOR);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/projects");

        accessDenied.recordDenied(request, 403, "Auditor access is limited to the user activity journal",
                "ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, TEAM_MEMBER, DEV, QA, SA");

        assertThat(captured().getDetails()).containsEntry("required_role",
                "ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, TEAM_MEMBER, DEV, QA, SA");
        // проверка назвала недостающую роль — отбор по коду access_denied_role такой отказ не теряет
        assertThat(captured().getErrorCode()).isEqualTo("access_denied_role");
    }

    @Test
    void foreignObjectIsAJournalDenialWithItsStableCodeAndTheObject() {
        login("alice", GlobalRole.ADMIN);
        String projectId = "11111111-1111-1111-1111-111111111111";
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/projects/" + projectId + "/rules");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/projects/{projectId}/rules");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, java.util.Map.of("projectId", projectId));

        accessDenied.recordDenied(request, 404, new ForeignObjectDeniedException("Project not found: " + projectId));

        UserActivityRecord record = captured();
        assertThat(record.getErrorCode()).isEqualTo("access_denied_foreign_object");
        assertThat(record.getErrorMessage()).isNull();
        // роли у проверки на уровне объекта нет — ключ всё равно называет это прямо
        assertThat(record.getDetails()).containsEntry("required_role", "n/a (object-level access)");
        // клиенту по-прежнему отвечают «не найдено», а журнал называет отказ отказом
        assertThat(record.getDetails()).doesNotContainKey("reason")
                .doesNotContainValue("Project not found: " + projectId);
        // код состояния ответа клиенту не меняется
        verify(contextAdapter).of(request, 404);
        assertThat(record.getEntityType()).isEqualTo("project");
        assertThat(record.getEntityId()).isEqualTo(projectId);
        assertThat(record.getProjectId()).isEqualTo(UUID.fromString(projectId));
    }

    @Test
    void denialWithoutARoleKeepsTheGenericCodeAndTheCheckText() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/projects/11111111-1111-1111-1111-111111111111/runs");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/projects/{projectId}/runs");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                java.util.Map.of("projectId", "11111111-1111-1111-1111-111111111111"));

        accessDenied.recordDenied(request, 403, new ForbiddenException("TEAM_MEMBER cannot launch from product UI"));

        UserActivityRecord record = captured();
        assertThat(record.getErrorCode()).isEqualTo("access_denied");
        assertThat(record.getErrorMessage()).isNull();
        // ключ пишется всегда: проверка назвала отказ, а роль — нет, и это сказано прямо
        assertThat(record.getDetails()).containsEntry("required_role", "n/a (check names no role)");
        // список вложенного ресурса без своего идентификатора — отказ в проекте
        assertThat(record.getEntityType()).isEqualTo("project");
        assertThat(record.getEntityId()).isEqualTo("11111111-1111-1111-1111-111111111111");
    }

    @Test
    void anonymousRequestIsNotRecorded() {
        SecurityContextHolder.clearContext();

        accessDenied.recordDenied(new MockHttpServletRequest("GET", "/api/projects"), 403, "denied", null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void auditFailureNeverReachesTheCaller() {
        login("alice", GlobalRole.ADMIN);
        org.mockito.Mockito.doThrow(new IllegalStateException("journal down"))
                .when(recorder).recordAfterRequest(any());

        accessDenied.recordDenied(new MockHttpServletRequest("GET", "/api/projects"), 403, "denied", null);

        verify(recorder).recordAfterRequest(any());
    }

    @Test
    void firewallRejectionIsRecordedAnonymouslyOnceEvenIfTheThreadKeepsALogin() {
        // экран срабатывает до аутентификации: вход в контексте нити — не актёр этого запроса
        login("alice", GlobalRole.ADMIN);
        String path = "/api/admin/users/../admin/users";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        when(contextAdapter.of(request, 400))
                .thenReturn(new ActivityRequestContext("203.0.113.5", "UA", "GET", path, "r-1", 400));
        String reason = "The request was rejected because the URL contained a potentially malicious String \"../\"";

        accessDenied.recordRejected(request, 400);
        accessDenied.recordRejected(request, 400);

        UserActivityRecord record = captured();
        assertThat(record.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(record.getUserId()).isEqualTo("anonymous");
        assertThat(record.getDisplayName()).isEqualTo("anonymous");
        assertThat(record.getOnBehalfOf()).isNull();
        assertThat(record.getAction()).isEqualTo("http.get");
        assertThat(record.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(record.getErrorCode()).isEqualTo("request_rejected");
        assertThat(record.getErrorMessage()).isNull();
        assertThat(record.getDetails()).containsEntry("resource", path).doesNotContainKey("reason");
        assertThat(record.getContext().statusCode()).isEqualTo(400);
        // один запрос — одно событие
        verify(contextAdapter).of(request, 400);
    }

    // маршрут закрыт для всех: код остаётся общим — роли, которой не хватило, не существует
    @Test
    void denyAllRouteKeepsTheGenericCodeAndSaysNoRoleWouldDo() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/h2-console/x");

        accessDenied.recordDenied(request, 403, "Access denied", AccessDeniedRecorder.REQUIRED_ROLE_DENY_ALL);

        UserActivityRecord record = captured();
        assertThat(record.getErrorCode()).isEqualTo("access_denied");
        assertThat(record.getDetails()).containsEntry("required_role", "none (deny-all route)");
    }

    // проверка знает роль, не бросая исключения (матчитер адреса): код называет роль, а не «прочий отказ»
    @Test
    void roleNamedWithoutAnExceptionPromotesTheCode() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/external/v1/runs");

        accessDenied.recordDenied(request, 403, "Access denied: an API key is required", "API_KEY");

        UserActivityRecord record = captured();
        assertThat(record.getErrorCode()).isEqualTo("access_denied_role");
        assertThat(record.getDetails()).containsEntry("required_role", "API_KEY");
        assertThat(record.getDetails()).doesNotContainKey("handler");
    }

    // кто отказал: метод контроллера, до которого дошёл запрос
    @Test
    void denialNamesTheControllerMethodWhenTheRequestReachedIt() throws Exception {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/admin/users/1");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/admin/users/{userId}");
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE,
                new HandlerMethod(new RefusingController(), RefusingController.class.getDeclaredMethod("update")));

        accessDenied.recordDenied(request, 403, new AccessDeniedException("Access Denied"));

        assertThat(captured().getDetails()).containsEntry("handler", "RefusingController#update");
    }

    // у запуска нет проекта в пути: отказ относится к проекту, и он берётся из справочника

    // запрос нёс действующий вход: отказ относится к его владельцу, хотя экран сработал до аутентификации
    @Test
    void firewallRejectionWithAValidSessionIsAttributedToIt() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/users;x=1");
        request.addHeader("Authorization", "Bearer session-token");
        AccessDeniedRecorder attributing = attributing(() -> java.util.Optional.of(
                new CredentialIdentifier.Identified("alice", "Alice", "session-1", "session", null)));
        String reason = "The request was rejected because the URL contained a potentially malicious String \";\"";

        attributing.recordRejected(request, 400);

        UserActivityRecord record = coalesced();
        assertThat(record.getUserId()).isEqualTo("alice");
        assertThat(record.getDisplayName()).isEqualTo("Alice");
        assertThat(record.getErrorCode()).isEqualTo("request_rejected");
        assertThat(record.getDetails()).containsEntry("identified_after_rejection", true);
        // сессию и способ входа поставил не фильтр — их записал сам журнал
        assertThat(record.getContext().sessionId()).isEqualTo("session-1");
        assertThat(record.getContext().authMethod()).isEqualTo("session");
        assertThat(record.getContext().statusCode()).isEqualTo(400);
        // сам токен в событии нет
        assertThat(record.toString()).doesNotContain("session-token");
    }

    @Test
    void firewallRejectionWithAnApiKeyIsAttributedToTheKeyCreator() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "//api/admin/users");
        request.addHeader("Authorization", "ApiKey hgd_x");
        AccessDeniedRecorder attributing = attributing(() -> java.util.Optional.of(
                new CredentialIdentifier.Identified("admin", null, "key-1", "api_key", "api_key:ci")));

        attributing.recordRejected(request, 400);

        UserActivityRecord record = coalesced();
        assertThat(record.getUserId()).isEqualTo("admin");
        assertThat(record.getOnBehalfOf()).isEqualTo("api_key:ci");
        assertThat(record.getContext().authMethod()).isEqualTo("api_key");
    }

    // вход в заголовке не прошёл проверку: отказ остаётся анонимным
    @Test
    void firewallRejectionWithACredentialThatFailedIsAnonymous() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/users;x=1");
        request.addHeader("Authorization", "Bearer forged");
        AccessDeniedRecorder attributing = attributing(java.util.Optional::empty);

        attributing.recordRejected(request, 400);

        UserActivityRecord record = coalesced();
        assertThat(record.getUserId()).isEqualTo("anonymous");
        assertThat(record.getDetails()).doesNotContainKey("identified_after_rejection");
        assertThat(record.getContext().sessionId()).isNull();
    }

    @Test
    void identifierFailureLeavesTheRejectionAnonymousAndRecorded() {
        CredentialIdentifier failing = mock(CredentialIdentifier.class);
        when(failing.identify(any())).thenThrow(new IllegalStateException("lookup failed"));
        AccessDeniedRecorder attributing = attributing(failing);

        attributing.recordRejected(new MockHttpServletRequest("GET", "/api/admin/../x"), 400);

        assertThat(coalesced().getUserId()).isEqualTo("anonymous");
    }

    // экран дешевле любой проверки: поток отклонённых запросов с одного адреса по одной причине — строка за окно
    @Test
    void firewallRejectionsFromOneAddressAreMergedWithoutTheReasonText() {
        AccessDeniedRecorder attributing = attributing(java.util.Optional::empty);
        when(contextAdapter.of(any(), org.mockito.ArgumentMatchers.eq(400)))
                .thenReturn(new ActivityRequestContext("203.0.113.5", "UA", "GET", "/x", "r", 400));

        attributing.recordRejected(new MockHttpServletRequest("GET", "/api/admin/users;a=1"), 400);
        attributing.recordRejected(new MockHttpServletRequest("GET", "/api/projects;b=2"), 400);
        attributing.recordRejected(new MockHttpServletRequest("GET", "/api/runs;c=3"), 400);

        List<UserActivityRecord> events = coalesced(1);
        assertThat(events.getFirst().getCoalesceCount()).isEqualTo(1);
        assertThat(events.getFirst().getErrorCode()).isEqualTo(AccessDeniedRecorder.CODE_REJECTED);
        assertThat(events.getFirst().getErrorMessage()).isNull();
        assertThat(events.getFirst().getDetails()).containsKey("resource").doesNotContainKey("reason");
    }

    /** Запись со слиянием повторов и с опознаванием входа: рекордер общий, контекст — как его даёт адаптер запроса. */
    private AccessDeniedRecorder attributing(
            java.util.function.Supplier<java.util.Optional<CredentialIdentifier.Identified>> identity) {
        CredentialIdentifier identifier = mock(CredentialIdentifier.class);
        when(identifier.identify(any())).thenAnswer(call -> identity.get());
        return attributing(identifier);
    }

    private AccessDeniedRecorder attributing(CredentialIdentifier identifier) {
        when(contextAdapter.of(any(), org.mockito.ArgumentMatchers.eq(400)))
                .thenReturn(new ActivityRequestContext("127.0.0.1", "UA", "GET", "/x", "r-1", 400));
        return new AccessDeniedRecorder(recorder, new DefaultActivityDetailsSanitizer(new ObjectMapper()), contextAdapter,
                new AuthEventCoalescer(60, recorder::record), identifier);
    }

    private UserActivityRecord coalesced() {
        return coalesced(1).getFirst();
    }

    /** События, ушедшие рекордеру через слияние: событие, открывшее окно, и повторы закрывшихся окон. */
    private List<UserActivityRecord> coalesced(int count) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(count)).record(captor.capture());
        return captor.getAllValues();
    }

    static class RefusingController {
        void update() {
        }
    }

    @Test
    void firewallRejectionSurvivesAJournalFailure() {
        org.mockito.Mockito.doThrow(new IllegalStateException("journal down"))
                .when(recorder).recordAfterRequest(any());

        accessDenied.recordRejected(new MockHttpServletRequest("GET", "/api/admin/../x"), 400);

        verify(recorder).recordAfterRequest(any());
    }

    private static void login(String username, GlobalRole role) {
        User user = User.builder().id(UUID.randomUUID()).username(username).displayName(username).globalRole(role).build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, java.util.List.of()));
    }

    private UserActivityRecord captured() {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).recordAfterRequest(captor.capture());
        return captor.getValue();
    }
}
