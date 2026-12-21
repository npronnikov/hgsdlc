package ru.hgd.sdlc.adapters.rest.useractivity;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityResolver;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityProjection;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.adapters.http.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.service.UserActivityViewCoalescer;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ConflictException;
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
    private static final String GATE_ID = "66666666-6666-6666-6666-666666666666";

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final SystemSettingStore settingStore = mock(SystemSettingStore.class);
    private final AssistantConversationRepository conversationRepository = mock(AssistantConversationRepository.class);
    private final AssistantProposalRepository proposalRepository = mock(AssistantProposalRepository.class);
    private final ActivityEntityResolver entityResolver = mock(ActivityEntityResolver.class);
    private final ActivityEntityProjection projections = mock(ActivityEntityProjection.class);

    private final ActivityDetailsSanitizer sanitizer = new DefaultActivityDetailsSanitizer(new ObjectMapper());
    private final ServletRequestContextAdapter contextAdapter =
            new ServletRequestContextAdapter(new AuditUserActivityProperties());
    private final UserActivityHttpInterceptor interceptor = new UserActivityHttpInterceptor(recorder,
            sanitizer, settingStore, conversationRepository, proposalRepository, contextAdapter,
            new UserActivityViewCoalescer(new AuditUserActivityProperties()),
            new AccessDeniedRecorder(recorder, sanitizer, contextAdapter, entityResolver),
            entityResolver, new ActivityEntityChanges(projections));

    private static final UUID INCARNATION = UUID.fromString("55555555-5555-5555-5555-555555555555");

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
    void failureToRecordARequestLogsThePathMasked() throws Exception {
        doThrow(new IllegalStateException("journal down")).when(recorder).recordAfterRequest(any());
        Logger logger = (Logger) LoggerFactory.getLogger(UserActivityHttpInterceptor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            // токен в пути запроса
            begin("PUT", "/api/projects/{projectId}/mcp-servers/{id}",
                    Map.of("projectId", PROJECT_ID, "id", "tok=opaque-canary-token"));
            request.setRequestURI("/api/projects/" + PROJECT_ID + "/mcp-servers/tok=opaque-canary-token");
            finish(200, null, null);

            // журнал приложения получает путь с той же маскировкой, что и событие
            assertThat(appender.list).singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                    .contains("user_activity_http_record_failed").contains("[redacted]")
                    .doesNotContain("opaque-canary-token"));
        } finally {
            logger.detachAppender(appender);
        }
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
        complete("PUT", "/api/settings/runtime", Map.of(), 403,
                new ForbiddenException("Only administrators", "ADMIN, FLOW_CONFIGURATOR"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(event.getErrorCode()).isEqualTo("access_denied_role");
        assertThat(event.getErrorMessage()).isEqualTo("Only administrators");
        assertThat(event.getAction()).isEqualTo("settings.runtime.update");
        assertThat(event.getDetails()).containsEntry("resource", "/api/settings/runtime")
                .containsEntry("reason", "Only administrators")
                .containsEntry("required_role", "ADMIN, FLOW_CONFIGURATOR");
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
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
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

    /** Состояние рабочих узлов, метрик и расписания системных задач — просмотр раздела администрирования. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/runtime/server-state/workers|workers|runtime.server_state.workers.get",
            "/api/runtime/server-state/metrics|metrics|runtime.server_state.metrics.get",
            "/api/settings/jobs|jobs|settings.jobs.get",
            "/api/settings/first-run|first-run|settings.first_run.get"
    })
    void workerAndJobStateAreReadAsAdministrationSections(String pattern, String section, String action) throws Exception {
        complete("GET", pattern, Map.of(), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo("admin_section");
        assertThat(event.getDetails()).containsEntry("view_kind", "admin_section").containsEntry("section", section);
    }

    @Test
    void workerCommandIsAnAdministrativeActionOnTheWorker() throws Exception {
        begin("POST", "/api/runtime/server-state/workers/drain", Map.of());
        ActivityRequestDetails.add(request, Map.of("worker_id", "worker-7", "incarnation_id", INCARNATION.toString()));
        finish(204, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getAction()).isEqualTo("runtime.server_state.workers.drain");
        assertThat(event.getEntityType()).isEqualTo("worker");
        assertThat(event.getEntityId()).isEqualTo("worker-7");
        assertThat(event.getEntityTitle()).isEqualTo("worker-7");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getUserId()).isEqualTo("alice");
        assertThat(event.getDetails()).containsEntry("worker_id", "worker-7")
                .containsEntry("incarnation_id", INCARNATION.toString());
    }

    @Test
    void failedWorkerCommandLeavesARowWithTheWorkerAndTheError() throws Exception {
        // advice уже превратил исключение в ответ и оставил его в атрибуте запроса
        begin("POST", "/api/runtime/server-state/workers/shutdown", Map.of());
        ActivityRequestDetails.add(request, Map.of("worker_id", "worker-7"));
        finish(409, new ConflictException("Worker worker-7 is not registered"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getAction()).isEqualTo("runtime.server_state.workers.shutdown");
        assertThat(event.getEntityType()).isEqualTo("worker");
        assertThat(event.getEntityId()).isEqualTo("worker-7");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("conflict");
        assertThat(event.getErrorMessage()).isEqualTo("Worker worker-7 is not registered");
        assertThat(event.getDetails()).containsEntry("worker_id", "worker-7");
    }

    @Test
    void workerCommandGoesThroughThePipelineFromTheBodyToTheEvent() throws Exception {
        // настоящий конвейер MVC: тело читает конвертер, advice снимает узел, перехватчик пишет событие
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new WorkerCommands())
                .setControllerAdvice(new ActivityDecisionBodyAdvice(new ActivityEntityChanges(projections)))
                .addInterceptors(interceptor)
                .build();

        mvc.perform(MockMvcRequestBuilders.post("/api/runtime/server-state/workers/drain")
                        .contentType("application/json")
                        .content("{\"worker_id\":\"worker-7\",\"incarnation_id\":\"" + INCARNATION + "\"}"))
                .andExpect(MockMvcResultMatchers.status().isNotFound());

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getAction()).isEqualTo("runtime.server_state.workers.drain");
        assertThat(event.getEntityType()).isEqualTo("worker");
        assertThat(event.getEntityId()).isEqualTo("worker-7");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorMessage()).isEqualTo("Worker not found");
        assertThat(event.getDetails()).containsEntry("worker_id", "worker-7")
                .containsEntry("incarnation_id", INCARNATION.toString());
    }

    @RestController
    static class WorkerCommands {

        @PostMapping("/api/runtime/server-state/workers/drain")
        public void drain(@RequestBody DrainBody body) {
            throw new WorkerNotFound();
        }
    }

    record DrainBody(@JsonProperty("worker_id") String workerId,
                     @JsonProperty("incarnation_id") UUID incarnationId) {
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    static class WorkerNotFound extends RuntimeException {
        WorkerNotFound() {
            super("Worker not found");
        }
    }

    @Test
    void workerCommandWithoutABodyIsStillRecorded() throws Exception {
        // тело не разобралось — идентификатора узла нет, но действие с результатом остаётся
        complete("POST", "/api/runtime/server-state/workers/recovery/confirm", Map.of(), 400, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getAction()).isEqualTo("runtime.server_state.workers.recovery.confirm");
        assertThat(event.getEntityType()).isEqualTo("worker");
        assertThat(event.getEntityId()).isNull();
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
    }

    @Test
    void firstRunModelIsAChangeOfPlatformSettings() throws Exception {
        begin("PUT", "/api/settings/first-run/model", Map.of());
        when(settingStore.loadAll()).thenReturn(
                Map.of("agent.default_model", setting("qwen-legacy")),
                Map.of("agent.default_model", setting("qwen-next")));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getAction()).isEqualTo("settings.first_run.model.update");
        assertThat(event.getEntityType()).isEqualTo("system_settings");
        assertThat(event.getEntityId()).isEqualTo("first-run");
        assertThat(event.getDetails()).containsKey("agent.default_model");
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

    // список сущностей называет идентификаторы показанных записей — хвост списка; содержимого записей нет
    @Test
    void listOfEntitiesNamesTheShownIdentifiers() throws Exception {
        begin("GET", "/api/projects", Map.of());
        ActivityResponseFacts.capture(request, List.of(new Created("p-1"), new Created("p-2"), new Created("p-3")));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getDetails()).containsEntry("records_number", 3)
                .containsEntry("shown_ids", List.of("p-1", "p-2", "p-3"))
                .doesNotContainKey("shown_ids_truncated");
    }

    // больше записей, чем событие называет: хвост обрезан до предела, и это сказано
    @Test
    void longListNamesTheTailAndSaysItIsCut() throws Exception {
        List<Created> rows = new java.util.ArrayList<>();
        for (int i = 1; i <= ActivityResponseFacts.MAX_SHOWN_IDS + 20; i++) {
            rows.add(new Created("p-" + i));
        }
        begin("GET", "/api/projects", Map.of());
        ActivityResponseFacts.capture(request, rows);
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        List<?> shown = (List<?>) event.getDetails().get("shown_ids");
        assertThat(shown).hasSize(ActivityResponseFacts.MAX_SHOWN_IDS);
        assertThat(shown.get(shown.size() - 1)).isEqualTo("p-" + (ActivityResponseFacts.MAX_SHOWN_IDS + 20));
        assertThat(event.getDetails()).containsEntry("shown_ids_truncated", true);
    }

    // дозагрузка того же списка внутри окна: показано больше — отдельное событие с новым составом;
    // то же число записей (обновление страницы) слито, как прежде
    @Test
    void loadingMoreOfTheSameListIsJournaledAgainWithTheNewTail() throws Exception {
        List<Created> firstPage = List.of(new Created("p-1"), new Created("p-2"));
        begin("GET", "/api/projects", Map.of());
        ActivityResponseFacts.capture(request, firstPage);
        finish(200, null, null);
        begin("GET", "/api/projects", Map.of());
        ActivityResponseFacts.capture(request, firstPage);
        finish(200, null, null);
        begin("GET", "/api/projects", Map.of());
        ActivityResponseFacts.capture(request, List.of(new Created("p-1"), new Created("p-2"), new Created("p-3")));
        finish(200, null, null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).recordAfterRequest(events.capture());
        UserActivityRecord loaded = events.getAllValues().get(1);
        assertThat(loaded.getDetails()).containsEntry("records_number", 3)
                .containsEntry("shown_ids", List.of("p-1", "p-2", "p-3"));
    }

    // списки внутри объекта ответа (команды и проекты в аналитике) названы по имени списка
    @Test
    void namedListsOfAnObjectAreNamedInTheViewEvent() throws Exception {
        begin("GET", "/api/analytics/options", Map.of());
        ActivityResponseFacts.capture(request, new WorkersState(List.of(new Created("11111111-1111-1111-1111-111111111111"))));
        finish(200, null, null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).recordAfterRequest(events.capture());
        assertThat(events.getValue().getDetails().get("shown_lists"))
                .isEqualTo(Map.of("workers", List.of("11111111-1111-1111-1111-111111111111")));
        assertThat(events.getValue().getDetails()).doesNotContainKey("shown_ids");
    }

    // чем задан показанный список: параметры выборки; тот же список с другим фильтром — другой просмотр
    @Test
    void listOfEntitiesNamesItsQueryAndAnotherFilterIsAnotherView() throws Exception {
        request.setParameter("status", "FAILED");
        request.setParameter("team_id", "team-1");
        begin("GET", "/api/runs", Map.of());
        ActivityResponseFacts.capture(request, List.of(new Created("r-1")));
        finish(200, null, null);
        request.setParameter("status", "COMPLETED");
        begin("GET", "/api/runs", Map.of());
        ActivityResponseFacts.capture(request, List.of(new Created("r-2")));
        finish(200, null, null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).recordAfterRequest(events.capture());
        assertThat(events.getAllValues().get(0).getDetails().get("query"))
                .isEqualTo(Map.of("status", "FAILED", "team_id", "team-1"));
        assertThat(events.getAllValues().get(1).getDetails().get("query"))
                .isEqualTo(Map.of("status", "COMPLETED", "team_id", "team-1"));
    }

    // секрет в значении фильтра не попадает в событие
    @Test
    void secretInAQueryValueIsMaskedInTheViewEvent() throws Exception {
        request.setParameter("token", "tok=abc123def456ghi789");
        begin("GET", "/api/runs", Map.of());
        ActivityResponseFacts.capture(request, List.of(new Created("r-1")));
        finish(200, null, null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).recordAfterRequest(events.capture());
        assertThat(String.valueOf(events.getValue().getDetails().get("query"))).doesNotContain("abc123");
    }

    // постраничный список: вторая страница по курсору показывает те же 50 записей, но другие — отдельное событие
    @Test
    void nextPageOfACursoredListIsJournaledThoughTheCountIsTheSame() throws Exception {
        begin("GET", "/api/skills/query", Map.of());
        ActivityResponseFacts.capture(request, List.of(new Created("s-1"), new Created("s-2")));
        finish(200, null, null);
        request.setParameter("cursor", "cursor-page-2");
        begin("GET", "/api/skills/query", Map.of());
        ActivityResponseFacts.capture(request, List.of(new Created("s-3"), new Created("s-4")));
        finish(200, null, null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).recordAfterRequest(events.capture());
        assertThat(events.getAllValues().get(1).getDetails()).containsEntry("shown_ids", List.of("s-3", "s-4"))
                .containsEntry("query", Map.of("cursor", "cursor-page-2"));
    }

    // чтение самого журнала называет номера показанных строк
    @Test
    void readingTheJournalNamesTheShownRows() throws Exception {
        request.setParameter("limit", "2");
        begin("GET", "/api/user-activity", Map.of());
        ActivityResponseFacts.capture(request, new JournalPage(List.of(new JournalRow(41), new JournalRow(42))));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("user_activity.list");
        assertThat(event.getDetails()).containsEntry("records_number", 2).containsEntry("shown_ids", List.of("41", "42"));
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
        // отказ — то же событие, что успех: отбор по типу не прячет неудачные попытки
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_USER_CHANGED);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo("user");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getContext().statusCode()).isEqualTo(status);
        assertThat(event.getErrorMessage()).isEqualTo("Login is already taken");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/settings/api-keys|400|settings.api_keys.create|api_key",
            "POST|/api/run-schedules/{scheduleId}/trigger|404|run_schedules.trigger|run_schedule"
    })
    void failureOnARouteWhoseSuccessIsWrittenByTheServiceIsWrittenByTheInterceptor(String method, String pattern,
                                                                                   int status, String action,
                                                                                   String entityType) throws Exception {
        complete(method, pattern, Map.of("scheduleId", "sch-1"), status, new ValidationException("rejected"),
                DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo(entityType);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getContext().statusCode()).isEqualTo(status);
    }

    @Test
    void failureAlreadyWrittenByTheServiceIsNotWrittenAgain() throws Exception {
        begin("POST", "/api/run-schedules/{scheduleId}/trigger", Map.of("scheduleId", "sch-1"));
        boundToRequest(contextAdapter::markFailureRecorded);
        finish(400, null, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void rejectedExternalGateCallbackIsJournaledAsAnAnonymousDenial() throws Exception {
        // маршрут открыт без входа: актёра в запросе нет
        SecurityContextHolder.clearContext();
        begin("POST", "/api/external-gates/callback/{runId}/{gateId}", Map.of("runId", RUN_ID, "gateId", GATE_ID));
        ActivityResponseFacts.captureError(request, Map.of("accepted", false, "error", "invalid callback token"));

        finish(401, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(event.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(event.getErrorCode()).isEqualTo("access_denied");
        assertThat(event.getErrorMessage()).isEqualTo("invalid callback token");
        assertThat(event.getEntityType()).isEqualTo("external_gate");
        assertThat(event.getEntityId()).isEqualTo(GATE_ID);
        assertThat(event.getDetails()).containsEntry("reason", "invalid callback token")
                .containsEntry("resource", "/api/external-gates/callback/{runId}/{gateId}");
        assertThat(event.getContext().statusCode()).isEqualTo(401);
    }

    @Test
    void rejectedCallbackThatPassedTheTokenIsNamedByItsStatusCode() throws Exception {
        SecurityContextHolder.clearContext();
        begin("POST", "/api/external-gates/callback/{runId}/{gateId}", Map.of("runId", RUN_ID, "gateId", GATE_ID));
        ActivityResponseFacts.captureError(request, Map.of("accepted", false, "error", "gate already terminal"));

        finish(410, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(event.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getErrorCode()).isEqualTo("http_410");
        assertThat(event.getErrorMessage()).isEqualTo("gate already terminal");
    }

    @Test
    void catalogueRepairIsJournaledAsAChangeOfTheCatalogueWithItsResult() throws Exception {
        begin("PUT", "/api/settings/catalog/repair", Map.of());
        ActivityResponseFacts.capture(request, new RepairResult("completed", "incremental", 3, 1, 2, 0, List.of()));

        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo("settings.catalog.repair.update");
        assertThat(event.getEntityType()).isEqualTo("catalog");
        assertThat(event.getEntityId()).isEqualTo("catalog");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getDetails()).containsEntry("repair_status", "completed").containsEntry("mode", "incremental")
                .containsEntry("scanned_skills", 3).containsEntry("inserted", 1).containsEntry("updated", 2)
                .containsEntry("skipped", 0).containsEntry("errors_number", 0);
        assertThat(event.getErrorCode()).isNull();
    }

    @Test
    void catalogueRepairThatFailedIsJournaledAsAFailureThoughTheAnswerIs200() throws Exception {
        begin("PUT", "/api/settings/catalog/repair", Map.of());
        ActivityResponseFacts.capture(request,
                new RepairResult("failed", "full_repair", 0, 0, 0, 0, List.of("x skipped: unreadable")));

        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("catalog_repair_failed");
        assertThat(event.getDetails()).containsEntry("repair_status", "failed").containsEntry("mode", "full_repair")
                // сами ошибки — пути и тексты — в журнал не идут, только их число
                .containsEntry("errors_number", 1);
        assertThat(String.valueOf(event.getDetails())).doesNotContain("unreadable");
    }

    /** Ответ ремонта каталога: параметры результата и список ошибок с путями. */
    record RepairResult(String status, String mode, int scannedSkills, int inserted, int updated, int skipped,
                        List<String> errors) {
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/projects/{projectId}/external-gates/adapters|400|projects.external_gates.adapters.create",
            "PUT|/api/projects/{projectId}/external-gates/adapters/{adapterId}|404|projects.external_gates.adapters.update",
            "POST|/api/projects/{projectId}/external-gates/adapters/{adapterId}/callback-token/rotate|409|projects.external_gates.adapters.callback_token.rotate.create"
    })
    void failedExternalGateAdapterOperationIsRecordedThoughSuccessIsLeftToTheService(String method, String pattern,
                                                                                       int status, String action) throws Exception {
        complete(method, pattern, Map.of("projectId", PROJECT_ID, "adapterId", "jenkins@1"), status,
                new ValidationException("Unsupported provider type: nope"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo("external_gate_adapter");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getContext().statusCode()).isEqualTo(status);
        assertThat(event.getErrorMessage()).isEqualTo("Unsupported provider type: nope");
    }

    @Test
    void unparseableBodyIsReportedWithTheTextTheClientSees() throws Exception {
        complete("POST", "/api/assistant/conversations", Map.of(), 400,
                new HttpMessageNotReadableException("JSON parse error: rejected value canary-body-value"),
                DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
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

    /** Ошибка доступа к данным записывается причиной от базы, а не текстом Spring с оператором. */
    @Test
    void dataAccessFailureIsJournaledWithTheDatabaseReasonNotTheStatement() throws Exception {
        begin("GET", "/api/projects", Map.of());
        response.setStatus(500);
        interceptor.afterCompletion(request, response, handler, new org.springframework.jdbc.BadSqlGrammarException(
                "PreparedStatementCallback", "select secret_column from secrets_table where token = 'x'",
                new java.sql.SQLException("Table \"SECRETS_TABLE\" not found; SQL statement:\nselect secret_column")));

        UserActivityRecord event = lastRecorded(1);
        // код ошибки — машинный, а не имя класса исключения
        assertThat(event.getErrorCode()).isEqualTo("internal_error");
        // текст Spring с оператором не берётся: запись несёт причину от базы (журнал убирает из неё оператор)
        assertThat(event.getErrorMessage()).startsWith("Table \"SECRETS_TABLE\" not found")
                .doesNotContain("PreparedStatementCallback").doesNotContain("secrets_table");
    }

    @Test
    void serverErrorOnReadIsRecordedAsFailedView() throws Exception {
        begin("GET", "/api/projects", Map.of());
        response.setStatus(500);
        interceptor.afterCompletion(request, response, handler, new IllegalStateException("boom"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("internal_error");
        assertThat(event.getContext().statusCode()).isEqualTo(500);
    }

    @Test
    void replayedIdempotentRequestIsNotRecordedAsANewAction() throws Exception {
        begin("POST", "/api/flows/{flowId}/save", Map.of("flowId", "f-1"));
        IdempotencyInterceptor.markReplay(request);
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
    void streamThatOutlivesTheCoalesceWindowIsStillWrittenOnce() throws Exception {
        // окно слияния короче потока: дольше окна повтор не сливается, поэтому protection — сама проверка флага
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setViewCoalesceSeconds(1);
        UserActivityHttpInterceptor shortWindow = new UserActivityHttpInterceptor(recorder, sanitizer, settingStore,
                conversationRepository, proposalRepository, contextAdapter, new UserActivityViewCoalescer(properties),
                new AccessDeniedRecorder(recorder, sanitizer, contextAdapter, entityResolver), entityResolver,
                new ActivityEntityChanges(projections));
        begin("GET", "/api/app-logs/stream", Map.of());

        shortWindow.preHandle(request, response, handler);
        shortWindow.afterConcurrentHandlingStarted(request, response, handler);
        Thread.sleep(1200);
        response = new MockHttpServletResponse();
        response.setStatus(200);
        shortWindow.afterCompletion(request, response, handler, null);

        verify(recorder, times(1)).recordAfterRequest(any());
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
        assertThat(event.getErrorCode()).isEqualTo("internal_error");
        assertThat(event.getErrorMessage()).isEqualTo("boom");
    }

    @Test
    void requestThatChangedNothingIsAFailureWithTheCodeTheServiceLeft() throws Exception {
        begin("POST", "/api/runs/{runId}/cancel", Map.of("runId", RUN_ID));
        // службе известно, что запуск уже завершён: ответ клиенту 200, отметка — в запросе
        boundToRequest(() ->
                contextAdapter.markNoEffect("run_already_finished", "Run is already finished: completed"));
        ActivityRequestDetails.add(request, Map.of("comment", "too late"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("runs.cancel");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("run_already_finished");
        assertThat(event.getErrorMessage()).isEqualTo("Run is already finished: completed");
        // событие не пропускается: факт обращения остаётся с комментарием и пометкой, что эффекта не было
        assertThat(event.getDetails()).containsEntry("effect", "none").containsEntry("comment", "too late");
        assertThat(event.getContext().statusCode()).isEqualTo(200);
    }

    @Test
    void noEffectMarkDoesNotTouchAFailedRequest() throws Exception {
        begin("POST", "/api/runs/{runId}/resume", Map.of("runId", RUN_ID));
        boundToRequest(() -> contextAdapter.markNoEffect("run_already_finished", "Run is already finished: completed"));
        finish(500, new IllegalStateException("boom"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("internal_error");
        assertThat(event.getErrorMessage()).isEqualTo("boom");
        assertThat(event.getDetails()).doesNotContainKey("effect");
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
    void assistantRequestNamesTheConversationByItsKindAndKeepsOnlyTheContextKeySize(String endpoint, String stream)
            throws Exception {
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
        // заголовок беседы — текст пользователя: объект назван родовым словом
        assertThat(event.getEntityTitle()).isEqualTo("conversation");
        // без контекста размера нет — строка «null» в журнал не попадает
        assertThat(event.getDetails()).isEqualTo(Map.of("stream", Boolean.valueOf(stream)));
        assertThat(events.getAllValues().get(1).getDetails())
                .isEqualTo(Map.of("stream", Boolean.valueOf(stream), "context_key_chars", 5));
    }

    @Test
    void streamThatEndedWithErrorIsJournaledAsAFailureWithTheClientsError() throws Exception {
        begin("POST", "/api/assistant/conversations/{id}/chat/stream", Map.of("id", UUID.randomUUID().toString()));
        ActivityStreamOutcome.failed(request, "validation_error", "message is required");
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ASSISTANT_REQUEST);
        // ответ 200: об исходе хода говорит только терминальная строка потока
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getErrorMessage()).isEqualTo("message is required");
        assertThat(event.getContext().statusCode()).isEqualTo(200);
    }

    @Test
    void streamThatEndedNormallyStaysASuccess() throws Exception {
        complete("POST", "/api/assistant/conversations/{id}/chat/stream", Map.of("id", UUID.randomUUID().toString()), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getErrorCode()).isNull();
        assertThat(event.getErrorMessage()).isNull();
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
        when(entityResolver.resolve(eq("run"), eq(RUN_ID), any()))
                .thenReturn(Optional.of(new ActivityEntityResolver.Reference("release-pipeline", UUID.fromString(RUN_ID))));
        when(entityResolver.resolve(eq("project"), eq("missing"), any())).thenThrow(new IllegalStateException("lookup failed"));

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

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"approve|APPROVE", "reject|REJECT"})
    void legacyCatalogueDecisionWithoutBodyIsNamedByTheRoute(String decision, String named) throws Exception {
        complete("POST", "/api/skills/{skillId}/versions/{version}/" + decision,
                Map.of("skillId", "skill-1", "version", "0.1"), 200, null);

        // тела у маршрута нет: решение, вид и версия берутся из маршрута, объект — запись каталога
        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("skills.versions." + decision);
        assertThat(event.getEntityType()).isEqualTo("skill");
        assertThat(event.getEntityId()).isEqualTo("skill-1");
        assertThat(event.getDetails()).containsEntry("decision", named).containsEntry("kind", "skill")
                .containsEntry("version", "0.1");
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
    void runNotCreatedFromProfileIsTheProfileNotARun() throws Exception {
        complete("POST", "/api/projects/{projectId}/launch-profiles/{profileId}/runs",
                Map.of("projectId", PROJECT_ID, "profileId", SERVER_ID), 404,
                new ru.hgd.sdlc.domain.shared.NotFoundException("Launch profile not found: " + SERVER_ID));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("projects.launch_profiles.runs");
        assertThat(event.getResult().name()).isEqualTo("FAILURE");
        // запуска не появилось: идентификатор в пути — профиль, из которого его хотели запустить
        assertThat(event.getEntityType()).isEqualTo("launch_profile");
        assertThat(event.getEntityId()).isEqualTo(SERVER_ID);
        assertThat(event.getProjectId()).isEqualTo(UUID.fromString(PROJECT_ID));
    }

    @Test
    void adapterConnectionCheckIsLeftToTheServiceUnlessTheRequestItselfFails() throws Exception {
        String route = "/api/projects/{projectId}/external-gates/adapters/{id}/test-connection";
        Map<String, String> variables = Map.of("projectId", PROJECT_ID, "id", SERVER_ID);

        // ответ 200 приходит и при отказе адаптера: исход записывает служба, которой он известен
        complete("POST", route, variables, 200, null);
        verify(recorder, never()).recordAfterRequest(any());

        complete("POST", route, variables, 500, new IllegalStateException("config rejected"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("projects.external_gates.adapters.test_connection");
        assertThat(event.getResult().name()).isEqualTo("FAILURE");
        assertThat(event.getContext().statusCode()).isEqualTo(500);
        assertThat(event.getErrorMessage()).isEqualTo("config rejected");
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

    /** Как в бою: запрос привязан к нити, поэтому служба оставляет отметку через контекст запроса. */
    private void boundToRequest(Runnable action) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            action.run();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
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
    record JournalRow(long seq) {
    }

    record JournalPage(List<JournalRow> items) {
    }
    record WorkersState(List<Created> workers) {
    }


    private static SystemSetting setting(String value) {
        return SystemSetting.builder().settingValue(value).updatedAt(Instant.now()).build();
    }

    private static User user(String username, String displayName) {
        return User.builder().id(UUID.randomUUID()).username(username).displayName(displayName)
                .enabled(true).globalRole(GlobalRole.ADMIN).build();
    }
}
