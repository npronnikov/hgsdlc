package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.core.MethodParameter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerMapping;
import ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.service.UserActivityViewCoalescer;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserActivityHttpInterceptorTest {

    private static final String RUN_ID = "11111111-1111-1111-1111-111111111111";
    private static final String PROJECT_ID = "22222222-2222-2222-2222-222222222222";
    private static final String SERVER_ID = "33333333-3333-3333-3333-333333333333";

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final SystemSettingStore settingStore = mock(SystemSettingStore.class);
    private final AssistantConversationRepository conversationRepository = mock(AssistantConversationRepository.class);
    private final AssistantProposalRepository proposalRepository = mock(AssistantProposalRepository.class);
    private final ActivityEntityResolver entityResolver = mock(ActivityEntityResolver.class);
    private final ActivityEntityProjection projections = mock(ActivityEntityProjection.class);

    private final ActivityDetailsSanitizer sanitizer = new ActivityDetailsSanitizer(new ObjectMapper());
    private final ServletRequestContextAdapter contextAdapter =
            new ServletRequestContextAdapter(new AuditUserActivityProperties());
    private final UserActivityHttpInterceptor interceptor = new UserActivityHttpInterceptor(recorder,
            sanitizer, settingStore, conversationRepository, proposalRepository, contextAdapter,
            new UserActivityViewCoalescer(new AuditUserActivityProperties()),
            new AccessDeniedRecorder(recorder, sanitizer, contextAdapter),
            entityResolver, new ActivityEntityChanges(projections));

    private final HandlerMethod handler;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    UserActivityHttpInterceptorTest() throws NoSuchMethodException {
        handler = new HandlerMethod(new Object(), Object.class.getMethod("toString"));
    }

    @BeforeEach
    void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                user("alice", "Alice A."), null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.42");
        request.addHeader("User-Agent", "JUnit/1");
        response = new MockHttpServletResponse();
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/run-schedules/{id}/pause|204|run_schedules.pause|run_schedule|SUCCESS",
            "POST|/api/projects|201|projects.create|project|SUCCESS",
            "DELETE|/api/projects/{id}/settings|404|projects.settings|project|FAILURE"
    })
    void mutationIsRecordedWithActionEntityAndResult(String method, String pattern, int status,
                                                      String action, String entityType, String result) throws Exception {
        complete(method, pattern, Map.of("id", "sch-1"), status, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo(entityType);
        assertThat(event.getEntityId()).isEqualTo("sch-1");
        assertThat(event.getResult().name()).isEqualTo(result);
        assertThat(event.getUserId()).isEqualTo("alice");
        assertThat(event.getDisplayName()).isEqualTo("Alice A.");
        assertThat(event.getContext().ip()).isEqualTo("203.0.113.42");
        assertThat(event.getContext().userAgent()).isEqualTo("JUnit/1");
        assertThat(event.getContext().httpMethod()).isEqualTo(method);
        assertThat(event.getContext().httpPath()).isEqualTo("/api/x");
        assertThat(event.getContext().statusCode()).isEqualTo(status);
        assertThat(event.getContext().requestId()).isNotBlank();
    }

    @Test
    void nestedProjectResourceIsTheEntityItself() throws Exception {
        complete("PUT", "/api/projects/{projectId}/mcp-servers/{id}",
                Map.of("projectId", PROJECT_ID, "id", SERVER_ID), 204, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("projects.mcp_servers.update");
        assertThat(event.getEntityType()).isEqualTo("mcp_server");
        assertThat(event.getEntityId()).isEqualTo(SERVER_ID);
        assertThat(event.getProjectId()).isEqualTo(UUID.fromString(PROJECT_ID));
    }

    @Test
    void runCreatedInsideProjectIsTheCreatedRun() throws Exception {
        begin("POST", "/api/projects/{projectId}/runs", Map.of("projectId", PROJECT_ID));
        ActivityResponseFacts.capture(request, new Created(RUN_ID));
        finish(201, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
        assertThat(event.getProjectId()).isEqualTo(UUID.fromString(PROJECT_ID));
    }

    @Test
    void projectIsIdentifiedByItsOwnId() throws Exception {
        complete("PATCH", "/api/projects/{projectId}", Map.of("projectId", PROJECT_ID), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getEntityType()).isEqualTo("project");
        assertThat(event.getEntityId()).isEqualTo(PROJECT_ID);
        assertThat(event.getProjectId()).isEqualTo(UUID.fromString(PROJECT_ID));
    }

    @Test
    void manualScheduleTriggerIsLeftToTheScheduleService() throws Exception {
        complete("POST", "/api/run-schedules/{scheduleId}/trigger", Map.of("scheduleId", RUN_ID), 200, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void changeOfTheEntityIsMergedIntoTheEvent() throws Exception {
        when(projections.tracked("project")).thenReturn(true);
        when(projections.read(eq("project"), eq(UUID.fromString(PROJECT_ID)), eq(UUID.fromString(PROJECT_ID)))).thenReturn(
                Optional.of(Map.of("name", "Payments", "status", "ACTIVE")),
                Optional.of(Map.of("name", "Payments", "status", "ARCHIVED")));

        complete("POST", "/api/projects/{projectId}/archive", Map.of("projectId", PROJECT_ID), 204, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getDetails()).isEqualTo(Map.of("changes",
                Map.of("status", Map.of("old", "ACTIVE", "new", "ARCHIVED"))));
    }

    @Test
    void failedRequestDoesNotReadTheStateAfter() throws Exception {
        when(projections.tracked("project")).thenReturn(true);

        complete("PATCH", "/api/projects/{projectId}", Map.of("projectId", PROJECT_ID), 400, null);

        verify(projections, times(1)).read(eq("project"), any(), any());
        assertThat(lastRecorded(1).getDetails()).isEmpty();
    }

    @Test
    void platformMcpServerIsTheEntityOfItsSettingsEvent() throws Exception {
        when(projections.tracked("mcp_server")).thenReturn(true);
        when(projections.read(eq("mcp_server"), eq(UUID.fromString(SERVER_ID)), isNull()))
                .thenReturn(Optional.of(Map.of("canonical_name", "git", "enabled", true)));

        begin("POST", "/api/settings/mcp-servers", Map.of());
        ActivityResponseFacts.capture(request, new Created(SERVER_ID));
        finish(201, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getEntityType()).isEqualTo("mcp_server");
        assertThat(event.getEntityId()).isEqualTo(SERVER_ID);
        assertThat(event.getDetails().get("created")).isEqualTo(Map.of("canonical_name", "git", "enabled", true));
    }

    @Test
    void savedCatalogueEntryCarriesItsNewVersion() throws Exception {
        begin("POST", "/api/flows/{flowId}/save", Map.of("flowId", "feature-to-pr"));
        ActivityResponseFacts.capture(request, new Versioned("3.2.0"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getEntityType()).isEqualTo("flow");
        assertThat(event.getEntityId()).isEqualTo("feature-to-pr");
        assertThat(event.getDetails()).containsEntry("version", "3.2.0");
    }

    @Test
    void deniedMutationIsRecordedAsAccessDeniedWithTheReason() throws Exception {
        complete("PUT", "/api/settings/runtime", Map.of(), 403, new ForbiddenException("Only administrators"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(event.getErrorCode()).isEqualTo("ForbiddenException");
        assertThat(event.getErrorMessage()).isEqualTo("Only administrators");
        assertThat(event.getAction()).isEqualTo("settings.runtime.update");
        assertThat(event.getDetails()).containsEntry("resource", "/api/settings/runtime")
                .containsEntry("reason", "Only administrators");
    }

    @Test
    void deniedReadIsRecordedAsAccessDeniedToo() throws Exception {
        complete("GET", "/api/runs/{runId}/audit", Map.of("runId", RUN_ID), 403,
                new org.springframework.security.access.AccessDeniedException("Access Denied"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(event.getAction()).isEqualTo("runs.audit");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
        assertThat(event.getDetails()).containsEntry("resource", "/api/runs/{runId}/audit");
    }

    @Test
    void handledExceptionIsReadFromTheRequestAttributeWithItsFullText() throws Exception {
        // advice уже превратил исключение в ответ и оставил его в атрибуте запроса
        complete("POST", "/api/projects", Map.of(), 400,
                new ValidationException("scm_provider_id is required"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getErrorCode()).isEqualTo("ValidationException");
        assertThat(event.getErrorMessage()).isEqualTo("scm_provider_id is required");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
    }

    @Test
    void createdEntityIdIsTakenFromTheResponse() throws Exception {
        complete("POST", "/api/runs", Map.of(), 201, null);
        // не успели: ответ не принёс идентификатор
        assertThat(lastRecorded(1).getEntityId()).isNull();

        UUID created = UUID.randomUUID();
        begin("POST", "/api/runs", Map.of());
        ActivityResponseFacts.capture(request, new Created(created.toString()));
        finish(201, null, null);

        assertThat(lastRecorded(2).getEntityId()).isEqualTo(created.toString());
    }

    @Test
    void readingAResourceIsRecordedAsAViewWithoutContent() throws Exception {
        begin("GET", "/api/runs/{runId}/audit", Map.of("runId", RUN_ID));
        ActivityResponseFacts.capture(request, List.of("e1", "e2", "e3", "e4"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getAction()).isEqualTo("runs.audit");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
        assertThat(event.getDetails()).containsEntry("view_kind", "log").containsEntry("section", "audit")
                .containsEntry("records_number", 4);
        assertThat(event.getCoalesceCount()).isEqualTo(1);
    }

    @Test
    void viewOfAnAdminSectionNamesTheSection() throws Exception {
        complete("GET", "/api/settings/mcp-servers", Map.of(), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getEntityType()).isEqualTo("admin_section");
        assertThat(event.getDetails()).containsEntry("view_kind", "admin_section").containsEntry("section", "mcp-servers");
    }

    @Test
    void repeatedViewOfTheSameResourceIsCoalesced() throws Exception {
        complete("GET", "/api/runs/{runId}", Map.of("runId", RUN_ID), 200, null);
        complete("GET", "/api/runs/{runId}", Map.of("runId", RUN_ID), 200, null);
        complete("GET", "/api/runs/{runId}", Map.of("runId", "22222222-2222-2222-2222-222222222222"), 200, null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).recordAfterRequest(events.capture());
        assertThat(events.getAllValues()).extracting(UserActivityRecord::getEntityId)
                .containsExactly(RUN_ID, "22222222-2222-2222-2222-222222222222");
    }

    @Test
    void serviceAndMetadataReadsAreNotViews() throws Exception {
        complete("GET", "/api/auth/me", Map.of(), 200, null);
        complete("GET", "/api/health", Map.of(), 200, null);
        complete("GET", "/api/system/version", Map.of(), 200, null);
        complete("GET", "/api/user-activity/summary", Map.of(), 200, null);
        complete("GET", "/api/user-activity/export", Map.of(), 200, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void readingTheJournalIsRecordedAsJournalAccessWithTheQueryAndTheNumberOfRecords() throws Exception {
        request.setParameter("types", "LOGIN");
        request.setParameter("q", "alice");
        begin("GET", "/api/user-activity", Map.of());
        ActivityResponseFacts.capture(request, new Paged(List.of("a", "b", "c")));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.JOURNAL_ACCESSED);
        assertThat(event.getAction()).isEqualTo("user_activity.list");
        assertThat(event.getEntityType()).isEqualTo("user_activity");
        assertThat(event.getDetails()).containsEntry("types", "LOGIN").containsEntry("q_length", 5).doesNotContainKey("q")
                .containsEntry("records_number", 3);
    }

    @Test
    void savingSettingsThatChangeNothingIsNotRecordedAsAChange() throws Exception {
        begin("PUT", "/api/settings/runtime", Map.of());
        finish(200, null, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void projectIdFromPathGoesToItsOwnField() throws Exception {
        complete("POST", "/api/projects/{projectId}/runs", Map.of("projectId", RUN_ID), 201, null);

        assertThat(lastRecorded(1).getProjectId()).isEqualTo(UUID.fromString(RUN_ID));
        assertThat(lastRecorded(1).getEntityId()).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/auth/login",
            "PATCH|/api/admin/users/{userId}",
            "PATCH|/api/settings/user-activity/assistant",
            "POST|/api/settings/api-keys",
            "POST|/api/run-schedules/{id}/trigger",
            "POST|/api/projects/{projectId}/external-gates/adapters",
            "PUT|/api/projects/{projectId}/external-gates/adapters/{id}",
            "POST|/api/projects/{projectId}/external-gates/adapters/{id}/callback-token/rotate"
    })
    void routesWithExplicitCaptureAreNotDuplicated(String method, String pattern) throws Exception {
        complete(method, pattern, Map.of(), 204, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void unauthenticatedRequestIsIgnored() throws Exception {
        SecurityContextHolder.clearContext();

        complete("POST", "/api/projects", Map.of(), 200, null);
        complete("GET", "/api/projects/{projectId}", Map.of("projectId", RUN_ID), 200, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void unauthorizedResponseIsIgnored() throws Exception {
        complete("POST", "/api/projects", Map.of(), 401, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void settingsChangeCarriesDiffOfChangedKeysOnly() throws Exception {
        Map<String, SystemSetting> before = new LinkedHashMap<>();
        before.put("runtime.ai_timeout_seconds", setting("900"));
        before.put("runtime.workspace_root", setting("/tmp/ws"));
        before.put("runtime.git_ssh_private_key", setting("old-key"));
        Map<String, SystemSetting> after = new LinkedHashMap<>();
        after.put("runtime.ai_timeout_seconds", setting("1800"));
        after.put("runtime.workspace_root", setting("/tmp/ws"));
        after.put("runtime.git_ssh_private_key", setting("new-key"));
        when(settingStore.loadAll()).thenReturn(before, after);

        complete("PUT", "/api/settings/runtime", Map.of(), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getAction()).isEqualTo("settings.runtime.update");
        assertThat(event.getDetails().get("runtime.ai_timeout_seconds"))
                .isEqualTo(Map.of("old", "900", "new", "1800"));
        // секретный ключ: виден факт изменения, но не значение
        assertThat(event.getDetails().get("runtime.git_ssh_private_key")).isEqualTo(Map.of("changed", true));
        assertThat(event.getDetails()).doesNotContainKey("runtime.workspace_root");
        assertThat(event.getDetails().toString()).doesNotContain("old-key").doesNotContain("new-key");
        verify(settingStore, times(2)).loadAll();
    }

    @Test
    void settingsChangeThatCreatesAKeyIsRecorded() throws Exception {
        Map<String, SystemSetting> before = new LinkedHashMap<>();
        before.put("runtime.ai_timeout_seconds", setting("900"));
        Map<String, SystemSetting> after = new LinkedHashMap<>();
        after.put("runtime.ai_timeout_seconds", setting("900"));
        after.put("runtime.new_key", setting("value"));
        when(settingStore.loadAll()).thenReturn(before, after);

        complete("PUT", "/api/settings/runtime", Map.of(), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getDetails().get("runtime.new_key")).isInstanceOfSatisfying(Map.class, change ->
                assertThat(change).containsEntry("old", null).containsEntry("new", "value"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/flows/validate|flows.validate|resource",
            "POST|/api/settings/mcp-servers/render-preview|settings.mcp_servers.render_preview|admin_section",
            "POST|/api/projects/{projectId}/mcp-servers/render-preview|projects.mcp_servers.render_preview|resource"
    })
    void postThatOnlyReadsIsAViewNotAMutation(String method, String pattern, String action, String viewKind)
            throws Exception {
        complete(method, pattern, Map.of("projectId", PROJECT_ID), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getDetails()).containsEntry("view_kind", viewKind);
        verify(settingStore, never()).loadAll();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/admin/users|400|admin.users.create",
            "PATCH|/api/admin/users/{userId}|404|admin.users.update",
            "DELETE|/api/admin/users/{userId}|409|admin.users.delete"
    })
    void failedAccountOperationIsRecordedThoughSuccessIsLeftToTheService(String method, String pattern, int status,
                                                                         String action) throws Exception {
        complete(method, pattern, Map.of("userId", "u-1"), status,
                new ValidationException("Login is already taken"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo("user");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getContext().statusCode()).isEqualTo(status);
        assertThat(event.getErrorMessage()).isEqualTo("Login is already taken");
    }

    @Test
    void unparseableBodyIsReportedWithTheTextTheClientSees() throws Exception {
        complete("POST", "/api/assistant/conversations", Map.of(), 400,
                new HttpMessageNotReadableException("JSON parse error: rejected value canary-body-value"),
                DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getErrorCode()).isEqualTo("HttpMessageNotReadableException");
        assertThat(event.getErrorMessage()).isEqualTo("Malformed request body or parameter");
    }

    @Test
    void beanValidationFailureNamesFieldsButNotRejectedValues() throws Exception {
        complete("POST", "/api/projects", Map.of(), 400,
                new MethodArgumentNotValidException(new MethodParameter(Object.class.getMethod("toString"), -1),
                        new BeanPropertyBindingResult(new Object(), "request") {{
                            addError(new FieldError("request", "name", "canary-rejected-value", false, null, null, "must not be blank"));
                            addError(new FieldError("request", "token", "canary-secret-value", false, null, null, "must not be blank"));
                        }}),
                DispatcherServlet.EXCEPTION_ATTRIBUTE);

        assertThat(lastRecorded(1).getErrorMessage()).isEqualTo("Validation failed: name, token");
    }

    @Test
    void serverErrorOnReadIsRecordedAsFailedView() throws Exception {
        begin("GET", "/api/projects", Map.of());
        response.setStatus(500);
        interceptor.afterCompletion(request, response, handler, new IllegalStateException("boom"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("IllegalStateException");
        assertThat(event.getContext().statusCode()).isEqualTo(500);
    }

    @Test
    void replayedIdempotentRequestIsNotRecordedAsANewAction() throws Exception {
        begin("POST", "/api/flows/{flowId}/save", Map.of("flowId", "f-1"));
        request.setAttribute(IdempotencyInterceptor.class.getName() + ".replay", Boolean.TRUE);
        finish(200, null, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void streamIsRecordedAsOpenedOnce() throws Exception {
        begin("GET", "/api/app-logs/stream", Map.of());

        interceptor.afterConcurrentHandlingStarted(request, response, handler);
        interceptor.preHandle(request, response, handler);
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getDetails()).containsEntry("view_kind", "log").containsEntry("section", "app-logs");
    }

    @Test
    void settingsRequestThatFailedWritesNoDiff() throws Exception {
        when(settingStore.loadAll()).thenReturn(Map.of("runtime.a", setting("1")));
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/settings/runtime");

        interceptor.preHandle(request, response, handler);
        response.setStatus(500);
        interceptor.afterCompletion(request, response, handler, new IllegalStateException("boom"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("IllegalStateException");
        assertThat(event.getErrorMessage()).isEqualTo("boom");
    }

    @Test
    void detailsLeftByTheControllerAreMergedIntoTheEvent() throws Exception {
        begin("POST", "/api/runtime/gates/{gateId}/review-decision", Map.of("gateId", "g-1"));
        ActivityRequestDetails.add(request, Map.of("decision", "APPROVE", "comment", "Ship it", "password", "never"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("runtime.gates.review_decision");
        assertThat(event.getEntityId()).isEqualTo("g-1");
        assertThat(event.getDetails()).containsEntry("decision", "APPROVE").containsEntry("comment", "Ship it");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = { "chat|false", "chat/stream|true" })
    void assistantRequestNamesTheConversationAndKeepsOnlyARealContextKey(String endpoint, String stream) throws Exception {
        var withoutContext = ru.hgd.sdlc.domain.assistant.AssistantConversationEntity.builder()
                .id(UUID.randomUUID()).title("New chat").build();
        var inRun = ru.hgd.sdlc.domain.assistant.AssistantConversationEntity.builder()
                .id(UUID.randomUUID()).title("Run chat").contextKey("run:1").build();
        when(conversationRepository.findById(withoutContext.getId())).thenReturn(Optional.of(withoutContext));
        when(conversationRepository.findById(inRun.getId())).thenReturn(Optional.of(inRun));

        complete("POST", "/api/assistant/conversations/{id}/" + endpoint, Map.of("id", withoutContext.getId().toString()), 200, null);

        complete("POST", "/api/assistant/conversations/{id}/" + endpoint, Map.of("id", inRun.getId().toString()), 200, null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).recordAfterRequest(events.capture());
        assertThat(events.getAllValues()).extracting(UserActivityRecord::getType)
                .containsOnly(UserActivityType.ASSISTANT_REQUEST);
        UserActivityRecord event = events.getAllValues().get(0);
        assertThat(event.getEntityId()).isEqualTo(withoutContext.getId().toString());
        assertThat(event.getEntityTitle()).isEqualTo("New chat");
        // без контекста ключа нет — строка «null» в журнал не попадает
        assertThat(event.getDetails()).isEqualTo(Map.of("stream", Boolean.valueOf(stream)));
        assertThat(events.getAllValues().get(1).getDetails())
                .isEqualTo(Map.of("stream", Boolean.valueOf(stream), "context_key", "run:1"));
    }

    @Test
    void apiKeyPrincipalIsRecordedOnBehalfOfTheKey() throws Exception {
        ApiKeyEntity key = mock(ApiKeyEntity.class);
        when(key.getCreatedBy()).thenReturn("ci-owner");
        when(key.getName()).thenReturn("gitlab-ci");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new ApiKeyAuthFilter.ApiKeyPrincipal(key), null, List.of(new SimpleGrantedAuthority("ROLE_API_KEY"))));

        complete("POST", "/api/external/v1/projects/{projectId}/runs", Map.of("projectId", RUN_ID), 201, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getUserId()).isEqualTo("ci-owner");
        assertThat(event.getOnBehalfOf()).isEqualTo("api_key:gitlab-ci");
        assertThat(event.getAction()).isEqualTo("projects.runs");
    }

    @Test
    void entityTitleAndProjectAreTakenFromTheReferenceAndNeverBreakTheEvent() throws Exception {
        when(entityResolver.resolve("run", RUN_ID))
                .thenReturn(Optional.of(new ActivityEntityResolver.Reference("release-pipeline", UUID.fromString(RUN_ID))));
        when(entityResolver.resolve("project", "missing")).thenThrow(new IllegalStateException("lookup failed"));

        complete("POST", "/api/runs/{runId}/cancel", Map.of("runId", RUN_ID), 200, null);
        complete("DELETE", "/api/projects/{id}", Map.of("id", "missing"), 204, null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).recordAfterRequest(events.capture());
        assertThat(events.getAllValues().get(0).getEntityTitle()).isEqualTo("release-pipeline");
        assertThat(events.getAllValues().get(0).getProjectId()).isEqualTo(UUID.fromString(RUN_ID));
        // ошибка справочника не мешает событию
        assertThat(events.getAllValues().get(1).getEntityId()).isEqualTo("missing");
        assertThat(events.getAllValues().get(1).getEntityTitle()).isNull();
    }

    @Test
    void publicationDecisionNamesTheEntityAndKeepsTheVersionInDetails() throws Exception {
        complete("POST", "/api/publications/skills/{skillId}/versions/{version}/reject",
                Map.of("skillId", "skill-1", "version", "3"), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getEntityType()).isEqualTo("skill");
        assertThat(event.getEntityId()).isEqualTo("skill-1");
        assertThat(event.getDetails()).containsEntry("kind", "skill").containsEntry("version", "3");
    }

    @Test
    void runCreatedFromProfileIsTheRunNotTheProfile() throws Exception {
        begin("POST", "/api/projects/{projectId}/launch-profiles/{profileId}/runs",
                Map.of("projectId", PROJECT_ID, "profileId", SERVER_ID));
        ActivityResponseFacts.capture(request, new Created(RUN_ID));
        finish(201, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("projects.launch_profiles.runs");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
    }

    @Test
    void externalApiLaunchIsARun() throws Exception {
        begin("POST", "/api/external/v1/runs/launch", Map.of());
        ActivityResponseFacts.capture(request, new Created(RUN_ID));
        finish(201, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("runs.launch.create");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"approve", "withdraw", "retry"})
    void publicationDecisionWithoutBodyIsNamedByTheRoute(String decision) throws Exception {
        complete("POST", "/api/publications/flows/{flowId}/versions/{version}/" + decision,
                Map.of("flowId", "flow-1", "version", "3"), 200, null);

        assertThat(lastRecorded(1).getDetails()).containsEntry("decision", decision);
    }

    @Test
    void auditFailureInAfterCompletionNeverEscapes() throws Exception {
        doThrow(new IllegalStateException("audit down")).when(recorder).recordAfterRequest(any());

        complete("POST", "/api/projects", Map.of(), 201, null);
    }

    private void complete(String method, String pattern, Map<String, String> variables, int status,
                           Exception failure) throws Exception {
        complete(method, pattern, variables, status, failure, null);
    }

    /** {@code failureAttribute} — имя атрибута запроса, в который advice кладёт обработанное исключение. */
    private void complete(String method, String pattern, Map<String, String> variables, int status,
                           Exception failure, String failureAttribute) throws Exception {
        begin(method, pattern, variables);
        finish(status, failure, failureAttribute);
    }

    private void begin(String method, String pattern, Map<String, String> variables) throws Exception {
        request.setRequestURI("/api/x");
        request.setMethod(method);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, variables);
        response = new MockHttpServletResponse();
        interceptor.preHandle(request, response, handler);
    }

    private void finish(int status, Exception failure, String failureAttribute) throws Exception {
        response.setStatus(status);
        if (failure != null && failureAttribute != null) {
            request.setAttribute(failureAttribute, failure);
            failure = null;
        }
        interceptor.afterCompletion(request, response, handler, failure);
    }

    private UserActivityRecord lastRecorded(int times) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(times)).recordAfterRequest(captor.capture());
        return captor.getAllValues().get(times - 1);
    }

    record Created(String id) {
    }

    record Versioned(String version) {
    }

    record Paged(List<String> items) {
    }

    private static SystemSetting setting(String value) {
        return SystemSetting.builder().settingValue(value).updatedAt(Instant.now()).build();
    }

    private static User user(String username, String displayName) {
        return User.builder().id(UUID.randomUUID()).username(username).displayName(displayName)
                .enabled(true).globalRole(GlobalRole.ADMIN).build();
    }
}
