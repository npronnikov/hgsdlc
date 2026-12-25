package ru.hgd.sdlc.adapters.rest.useractivity;

import ch.qos.logback.classic.Logger;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.adapters.http.auth.CredentialFingerprint;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityJournal;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestMarks;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultUserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsCache;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

class UserActivityHttpInterceptorTest {

    private static final String RUN_ID = "11111111-1111-1111-1111-111111111111";
    private static final String PROJECT_ID = "22222222-2222-2222-2222-222222222222";
    private static final String SERVER_ID = "33333333-3333-3333-3333-333333333333";
    private static final String GATE_ID = "66666666-6666-6666-6666-666666666666";
    private static final String PROPOSAL_ID = "44444444-4444-4444-4444-444444444444";
    private static final String NODE_EXECUTION_ID = "77777777-7777-7777-7777-777777777777";
    /** Ключ идемпотентности команды, на который запрос отвечает сохранённым ответом. */
    private static final String STORED_KEY = "7f000000-0000-4000-8000-000000000001";
    /** Признак повтора на запросе: его ставит идемпотентный совет контрольной плоскости. */
    private static final String REPLAYED = ActivityRequestMarks.REPLAYED;

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);

    private final ActivityDetailsSanitizer sanitizer = new DefaultActivityDetailsSanitizer(new ObjectMapper());
    private final ServletRequestContextAdapter contextAdapter =
            new ServletRequestContextAdapter(new AuditUserActivityProperties());
    private final AuditUserActivityProperties properties = new AuditUserActivityProperties();
    private final UserActivityHttpInterceptor interceptor = new UserActivityHttpInterceptor(recorder,
            sanitizer, properties, contextAdapter,
            new AccessDeniedRecorder(recorder, sanitizer, contextAdapter));

    private static final UUID INCARNATION = UUID.fromString("55555555-5555-5555-5555-555555555555");

    private final HandlerMethod handler;
    /** Идемпотентная команда: обработчик читает область квитанции из аннотации метода. */
    private final HandlerMethod idempotentHandler;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    /** Контроллер вне правила пакета: журнал записывает его вызовы по аннотации. */
    @ActivityJournal
    static class JournaledController {

        public void call() {
        }
    }

    UserActivityHttpInterceptorTest() throws NoSuchMethodException {
        handler = new HandlerMethod(new JournaledController(), JournaledController.class.getMethod("call"));
        idempotentHandler = new HandlerMethod(new IdempotentCommand(), IdempotentCommand.class.getMethod("save"));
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

    /** Успех ручного запуска пишет перехватчик — одно событие с актёром запроса и фактами, которые вручила служба. */
    @Test
    void manualScheduleTriggerSuccessIsASingleRowOfTheInterceptorWithTheFactsOfTheService() throws Exception {
        begin("POST", "/api/run-schedules/{scheduleId}/trigger", Map.of("scheduleId", RUN_ID));
        // службе запуска известны расписание и созданный запуск: она оставляет их журналу через контекст запроса
        ActivityRequestDetails.add(request, Map.of("schedule_id", RUN_ID, "flow", "night-build@0.1",
                "target_branch", "main", "run_id", "11111111-1111-1111-1111-111111111112"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo("run_schedules.trigger");
        assertThat(event.getEntityType()).isEqualTo("run_schedule");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
        // название расписания журнал не читает: объект назван идентификатором из пути
        assertThat(event.getEntityTitle()).isNull();
        assertThat(event.getUserId()).isEqualTo("alice");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getContext().statusCode()).isEqualTo(200);
        assertThat(event.getDetails()).containsEntry("schedule_id", RUN_ID).containsEntry("flow", "night-build@0.1")
                .containsEntry("target_branch", "main").containsEntry("run_id", "11111111-1111-1111-1111-111111111112");
        // снимков состояния и разницы полей в событии нет
        assertThat(event.getDetails()).doesNotContainKeys("changes", "created", "before", "after", "effect");
    }

    /** Неудача, которую служба не записывала (расписание изменилось за подготовкой): строка перехватчика несёт её факты. */
    @Test
    void manualScheduleTriggerFailureNotWrittenByTheServiceCarriesTheFactsLeftInTheRequest() throws Exception {
        begin("POST", "/api/run-schedules/{scheduleId}/trigger", Map.of("scheduleId", RUN_ID));
        ActivityRequestDetails.add(request, Map.of("schedule_id", RUN_ID, "flow", "night-build@0.1", "target_branch", "main"));
        finish(409, new ConflictException("Schedule changed during launch preparation"),
                DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("run_schedules.trigger");
        assertThat(event.getEntityType()).isEqualTo("run_schedule");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("conflict");
        assertThat(event.getDetails()).containsEntry("schedule_id", RUN_ID).containsEntry("flow", "night-build@0.1")
                .containsEntry("target_branch", "main");
    }

    @Test
    void platformMcpServerIsTheEntityOfItsSettingsEvent() throws Exception {
        begin("POST", "/api/settings/mcp-servers", Map.of());
        ActivityResponseFacts.capture(request, new Created(SERVER_ID));
        finish(201, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getEntityType()).isEqualTo("mcp_server");
        assertThat(event.getEntityId()).isEqualTo(SERVER_ID);
        // конфигурацию сервера журнал не читает: в событии только факт запроса
        assertThat(event.getDetails()).doesNotContainKeys("created", "changes", "before", "after");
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
    void deniedMutationIsRecordedAsAccessDeniedWithoutTheReasonText() throws Exception {
        complete("PUT", "/api/settings/runtime", Map.of(), 403,
                new ForbiddenException("Only administrators", "ADMIN, FLOW_CONFIGURATOR"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(event.getErrorCode()).isEqualTo("access_denied_role");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getAction()).isEqualTo("settings.runtime.update");
        assertThat(event.getDetails()).containsEntry("resource", "/api/settings/runtime")
                .doesNotContainKey("reason")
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
    void handledExceptionIsReadFromTheRequestAttributeAndNamedByItsCode() throws Exception {
        // advice уже превратил исключение в ответ и оставил его в атрибуте запроса
        complete("POST", "/api/projects", Map.of(), 400,
                new ValidationException("scm_provider_id is required"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getErrorMessage()).isNull();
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
        begin("GET", "/api/runs/{runId}/artifacts", Map.of("runId", RUN_ID));
        ActivityResponseFacts.capture(request, List.of("e1", "e2", "e3", "e4"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getAction()).isEqualTo("runs.artifacts");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
        assertThat(event.getDetails()).containsEntry("view_kind", "log").containsEntry("section", "artifacts")
                .containsEntry("records_number", 4);
        assertThat(event.getCoalesceCount()).isEqualTo(1);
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
    void failedWorkerCommandLeavesARowWithTheWorkerAndTheCode() throws Exception {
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
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getDetails()).containsEntry("worker_id", "worker-7");
    }

    @Test
    void workerCommandGoesThroughThePipelineFromTheBodyToTheEvent() throws Exception {
        // настоящий конвейер MVC: тело читает конвертер, advice снимает узел, перехватчик пишет событие
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new WorkerCommands())
                .setControllerAdvice(new ActivityDecisionBodyAdvice())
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
        assertThat(event.getErrorMessage()).isNull();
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
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getAction()).isEqualTo("settings.first_run.model.update");
        assertThat(event.getEntityType()).isEqualTo("system_settings");
        assertThat(event.getEntityId()).isEqualTo("first-run");
        assertThat(event.getDetails()).doesNotContainKey("agent.default_model");
    }

    // чтение самого журнала называет номера показанных строк
    @Test
    void readingTheJournalNamesTheShownRows() throws Exception {
        request.setParameter("limit", "2");
        begin("GET", "/api/user-activity", Map.of());
        ActivityResponseFacts.capture(request, new JournalPage(List.of(new JournalRow(41), new JournalRow(42)), null));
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
    void savingSettingsIsRecordedByTheFactOfTheRequest() throws Exception {
        begin("PUT", "/api/settings/runtime", Map.of());
        finish(200, null, null);

        // изменилось ли что-нибудь, журналу не известно: состояние настроек он не читает
        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("settings.runtime.update");
        assertThat(event.getEntityType()).isEqualTo("system_settings");
        assertThat(event.getEntityId()).isEqualTo("runtime");
        assertThat(event.getDetails()).isEmpty();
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
            "PATCH|/api/settings/user-activity/assistant"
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

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/flows/validate|flows.validate|resource",
            "POST|/api/settings/mcp-servers/render-preview|settings.mcp_servers.render_preview|resource",
            "POST|/api/projects/{projectId}/mcp-servers/render-preview|projects.mcp_servers.render_preview|resource"
    })
    void postThatOnlyReadsIsAViewNotAMutation(String method, String pattern, String action, String viewKind)
            throws Exception {
        complete(method, pattern, Map.of("projectId", PROJECT_ID), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getDetails()).containsEntry("view_kind", viewKind);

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
        assertThat(event.getErrorMessage()).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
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

    // ---------- вход и выход по паролю ----------

    /** Ответ входа: токен выданной сессии и вошедшая учётная запись. */
    record Account(String username) { }
    record LoginResponse(String token, Account user) { }

    /** Удачный вход: актёр — вошедшая учётная запись из ответа; у запроса без токена актёра нет. */
    @Test
    void successfulPasswordLoginIsWrittenForTheAccountThatLoggedIn() throws Exception {
        SecurityContextHolder.clearContext();
        begin("POST", "/api/auth/login", Map.of());
        ActivityResponseFacts.capture(request, new LoginResponse("session-token-of-bob", new Account("bob")));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.LOGIN);
        assertThat(event.getAction()).isEqualTo("auth.login");
        assertThat(event.getUserId()).isEqualTo("bob");
        assertThat(event.getAuthMethod()).isEqualTo("session");
        assertThat(event.getEntityType()).isEqualTo("auth_session");
        assertThat(event.getEntityId()).isEqualTo(CredentialFingerprint.token("session-token-of-bob")).hasSize(16);
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getDetails()).isNullOrEmpty();
        assertThat(event.getContext().statusCode()).isEqualTo(200);
        // сам токен — секрет: в событии только отпечаток
        assertThat(event.toString()).doesNotContain("session-token-of-bob");
    }

    /** Выход: актёр — вошедший, сессия узнаётся по отпечатку токена из заголовка. */
    @Test
    void logoutIsWrittenForTheAuthenticatedAccount() throws Exception {
        begin("POST", "/api/auth/logout", Map.of());
        request.addHeader("Authorization", "Bearer session-token-of-alice");
        finish(204, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.LOGOUT);
        assertThat(event.getAction()).isEqualTo("auth.logout");
        assertThat(event.getUserId()).isEqualTo("alice");
        assertThat(event.getDisplayName()).isEqualTo("Alice A.");
        assertThat(event.getEntityType()).isEqualTo("auth_session");
        assertThat(event.getEntityId()).isEqualTo(CredentialFingerprint.token("session-token-of-alice"));
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getErrorCode()).isNull();
        assertThat(event.getContext().statusCode()).isEqualTo(204);
        assertThat(event.toString()).doesNotContain("session-token-of-alice");
    }

    @Test
    void failedLogoutIsWrittenAsFailure() throws Exception {
        begin("POST", "/api/auth/logout", Map.of());
        request.addHeader("Authorization", "Bearer session-token-of-alice");
        finish(409, new ConflictException("session is busy"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.LOGOUT);
        assertThat(event.getUserId()).isEqualTo("alice");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("conflict");
        assertThat(event.getContext().statusCode()).isEqualTo(409);
    }

    /** Отказ входа пишет служба входа (401) или совет отклонённого тела (400): перехватчик не даёт ему второй строки. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"401", "400"})
    void rejectedPasswordLoginIsLeftToTheLoginService(int status) throws Exception {
        begin("POST", "/api/auth/login", Map.of());
        finish(status, status == 400 ? new ValidationException("rejected") : null,
                status == 400 ? DispatcherServlet.EXCEPTION_ATTRIBUTE : null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    /** Ответ входа без учётной записи — актёра нет, событие не пишется. */
    @Test
    void loginWhoseResponseNamesNoAccountIsNotWritten() throws Exception {
        begin("POST", "/api/auth/login", Map.of());
        ActivityResponseFacts.capture(request, new LoginResponse("session-token-of-bob", new Account(" ")));
        finish(200, null, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    /** Чтение учётной записи, конфигурации входа и каталога ролей журнал не ведёт. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"me", "config", "role-catalog"})
    void authReadsAreNotJournaled(String route) throws Exception {
        complete("GET", "/api/auth/" + route, Map.of(), 200, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void rejectedExternalGateCallbackIsJournaledAsAnAnonymousDenial() throws Exception {
        // маршрут открыт без входа: актёра в запросе нет
        SecurityContextHolder.clearContext();
        begin("POST", "/api/external-gates/callback/{runId}/{gateId}", Map.of("runId", RUN_ID, "gateId", GATE_ID));

        finish(401, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(event.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(event.getErrorCode()).isEqualTo("access_denied");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getEntityType()).isEqualTo("external_gate");
        assertThat(event.getEntityId()).isEqualTo(GATE_ID);
        assertThat(event.getDetails()).doesNotContainKey("reason")
                .containsEntry("resource", "/api/external-gates/callback/{runId}/{gateId}");
        assertThat(event.getContext().statusCode()).isEqualTo(401);
    }

    @Test
    void rejectedCallbackThatPassedTheTokenIsNamedByItsStatusCode() throws Exception {
        SecurityContextHolder.clearContext();
        begin("POST", "/api/external-gates/callback/{runId}/{gateId}", Map.of("runId", RUN_ID, "gateId", GATE_ID));

        finish(410, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(event.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getErrorCode()).isEqualTo("http_410");
        assertThat(event.getErrorMessage()).isNull();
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
            "POST|/api/projects/{projectId}/external-gates/adapters/{adapterId}/callback-token/rotate|409|projects.external_gates.adapters.callback_token.rotate"
    })
    void failedExternalGateAdapterOperationIsRecordedLikeAnyOtherFailure(String method, String pattern,
                                                                                       int status, String action) throws Exception {
        complete(method, pattern, Map.of("projectId", PROJECT_ID, "adapterId", "jenkins@1"), status,
                new ValidationException("Unsupported provider type: nope"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo("external_gate_adapter");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getContext().statusCode()).isEqualTo(status);
        assertThat(event.getErrorMessage()).isNull();
    }

    @Test
    void unparseableBodyIsReportedByItsStableCodeWithoutTheText() throws Exception {
        complete("POST", "/api/assistant/conversations", Map.of(), 400,
                new HttpMessageNotReadableException("JSON parse error: rejected value canary-body-value"),
                DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getErrorMessage()).isNull();
    }

    @Test
    void beanValidationFailureIsNamedByItsCodeOnly() throws Exception {
        complete("POST", "/api/projects", Map.of(), 400,
                new MethodArgumentNotValidException(new MethodParameter(Object.class.getMethod("toString"), -1),
                        new BeanPropertyBindingResult(new Object(), "request") {{
                            addError(new FieldError("request", "name", "canary-rejected-value", false, null, null, "must not be blank"));
                            addError(new FieldError("request", "token", "canary-secret-value", false, null, null, "must not be blank"));
                        }}),
                DispatcherServlet.EXCEPTION_ATTRIBUTE);

        assertThat(lastRecorded(1).getErrorMessage()).isNull();
    }

    /** Ошибка доступа к данным записывается причиной от базы, а не текстом Spring с оператором. */
    @Test
    void dataAccessFailureIsJournaledByItsCodeWithoutTheDatabaseText() throws Exception {
        begin("GET", "/api/runs/{runId}/file", Map.of("runId", RUN_ID));
        response.setStatus(500);
        interceptor.afterCompletion(request, response, handler, new org.springframework.jdbc.BadSqlGrammarException(
                "PreparedStatementCallback", "select secret_column from secrets_table where token = 'x'",
                new java.sql.SQLException("Table \"SECRETS_TABLE\" not found; SQL statement:\nselect secret_column")));

        UserActivityRecord event = lastRecorded(1);
        // код ошибки — машинный, а не имя класса исключения
        assertThat(event.getErrorCode()).isEqualTo("internal_error");
        // ни текст базы, ни оператор, ни имя таблицы в событии нет
        assertThat(event.getErrorMessage()).isNull();
        assertThat(String.valueOf(event.getDetails())).doesNotContain("SECRETS_TABLE").doesNotContain("secrets_table");
    }

    @Test
    void serverErrorOnReadIsRecordedAsFailedView() throws Exception {
        begin("GET", "/api/runs/{runId}/file", Map.of("runId", RUN_ID));
        response.setStatus(500);
        interceptor.afterCompletion(request, response, handler, new IllegalStateException("boom"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("internal_error");
        assertThat(event.getContext().statusCode()).isEqualTo(500);
    }

    /** Идемпотентная команда контрольной плоскости: метод отмечен аннотацией, называющей область квитанции. */
    @RestController
    static class IdempotentCommand {

        @ru.hgd.sdlc.adapters.rest.idempotency.Idempotent(scope = "flows.save")
        @PostMapping("/api/flows/{flowId}/save")
        public void save() {
        }
    }

    /**
     * Повтор идемпотентной команды: совет контрольной плоскости пометил запрос, контроллер вернул
     * сохранённый ответ. Журнал пишет обращение строкой с признаком повтора и не читает хранилище квитанций.
     */
    @Test
    void replayedIdempotentRequestIsRecordedWithTheReplayMark() throws Exception {
        begin("POST", "/api/flows/{flowId}/save", Map.of("flowId", "f-1"), idempotentHandler, STORED_KEY, true);
        // как в бою: запрос привязан к нити — признак повтора уходит в подробности запроса тем же путём, что факты службы
        boundToRequest(() -> {
            response.setStatus(200);
            interceptor.afterCompletion(request, response, handler, null);
        });

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo("flows.save");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getDetails()).containsEntry("replay", true);
    }

    /** Первое выполнение команды: признака повтора нет — действие записывается как обычное. */
    @Test
    void firstPerformanceOfAnIdempotentCommandIsRecorded() throws Exception {
        begin("POST", "/api/flows/{flowId}/save", Map.of("flowId", "f-1"), idempotentHandler, STORED_KEY);
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("flows.save");
        assertThat(event.getDetails()).doesNotContainKey("replay");
    }

    /** Отказ на повторенный ключ (другое тело под тем же ключом) — не повтор: отказ журнал записывает без признака. */
    @Test
    void requestRefusedForAReplayedKeyIsRecordedAsAFailure() throws Exception {
        begin("POST", "/api/flows/{flowId}/save", Map.of("flowId", "f-1"), idempotentHandler, STORED_KEY, true);
        finish(409, new ConflictException("Idempotency key reused with different request"),
                DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("flows.save");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getDetails()).doesNotContainKey("replay");
    }

    /** Ход ассистента с тем же ключом признака не несёт: повторенный вопрос записывается как обычное обращение. */
    @Test
    void repeatedAssistantTurnIsRecordedAsAnOrdinaryRequest() throws Exception {
        UUID conversation = UUID.randomUUID();
        begin("POST", "/api/assistant/conversations/{id}/chat", Map.of("id", conversation.toString()), handler,
                STORED_KEY);
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ASSISTANT_REQUEST);
        assertThat(event.getAction()).isEqualTo("assistant.request");
        assertThat(event.getDetails()).doesNotContainKey("replay");
    }

    /** Поток, отклонённый до сохранённого ответа (тело не прошло проверку): записывается отказ — и с признаком повтора. */
    @Test
    void assistantStreamThatEndedWithAnErrorIsRecorded() throws Exception {
        UUID conversation = UUID.randomUUID();

        begin("POST", "/api/assistant/conversations/{id}/chat/stream", Map.of("id", conversation.toString()), handler,
                STORED_KEY, true);
        ActivityStreamOutcome.failed(request, "validation_error", "message is required");
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("assistant.request");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getDetails()).doesNotContainKey("replay");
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
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/settings/runtime");

        interceptor.preHandle(request, response, handler);
        response.setStatus(500);
        interceptor.afterCompletion(request, response, handler, new IllegalStateException("boom"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("internal_error");
        assertThat(event.getErrorMessage()).isNull();
    }

    /** Повторная отмена запуска, который уже останавливается, названа своим кодом. */

    // ---------- команды над запуском: исход выражает код ответа, состояние запуска журнал не читает ----------

    /** Отмена запуска: успешный ответ — успешное действие; каким был запуск, журналу не известно. */
    @Test
    void cancelOfARunIsWrittenByTheAnswerCode() throws Exception {
        begin("POST", "/api/runs/{runId}/cancel", Map.of("runId", RUN_ID));
        ActivityRequestDetails.add(request, Map.of("effect", "cancelled"));
        finish(202, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("runs.cancel");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getErrorCode()).isNull();
        assertThat(event.getDetails()).containsEntry("effect", "cancelled");
    }

    @Test
    void detailsLeftByTheControllerAreMergedIntoTheEvent() throws Exception {
        begin("POST", "/api/runtime/gates/{gateId}/review-decision", Map.of("gateId", "g-1"));
        ActivityRequestDetails.add(request, Map.of("decision", "APPROVE", "verdict", "APPROVE", "password", "never"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("runtime.gates.review_decision");
        assertThat(event.getEntityId()).isEqualTo("g-1");
        assertThat(event.getDetails()).containsEntry("decision", "APPROVE").containsEntry("verdict", "APPROVE");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = { "chat|false", "chat/stream|true" })
    void assistantRequestNamesTheConversationByItsKind(String endpoint, String stream) throws Exception {
        UUID conversation = UUID.randomUUID();
        complete("POST", "/api/assistant/conversations/{id}/" + endpoint, Map.of("id", conversation.toString()), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ASSISTANT_REQUEST);
        assertThat(event.getEntityType()).isEqualTo("assistant_conversation");
        assertThat(event.getEntityId()).isEqualTo(conversation.toString());
        // заголовок беседы — текст пользователя: объект назван родовым словом
        assertThat(event.getEntityTitle()).isEqualTo("conversation");
        // запись беседы журнал не читает: параметр один — поток ли это
        assertThat(event.getDetails()).isEqualTo(Map.of("stream", Boolean.valueOf(stream)));
    }

    /** Ключ без двоеточия — экран или иной объект: остаётся ключом, вид из него не выводится. */

    /** Запись, сделанная прежде проверки ключа, идентификатором не стала: остаётся размером. */

    /** Ключ контекста выбирает клиент: идентификатор в неканонической записи и значение вида секрета остаются размером. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = { "run:1-1-1-1-1|13", "run:dead-beef-cafe-babe-feed|28",
            "screen:AKIAIOSFODNN7EXAMPLE|27", "screen:ghp_abcdefghijklmnopqrstuvwxyz0123456789|47" })

    /** Справочник беседы не ответил: вопрос остаётся в журнале без контекста. */

    @Test
    void assistantDecisionIsNamedByTheActionOfTheBody() throws Exception {
        // решение называет тело: совет оставляет его в запросе
        begin("POST", "/api/assistant/proposals/{id}/decide", Map.of("id", PROPOSAL_ID));
        ActivityRequestDetails.add(request, Map.of("decision", "accept"));
        finish(200, null, null);
        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ASSISTANT_DECIDED);
        assertThat(event.getEntityType()).isEqualTo("assistant_proposal");
        assertThat(event.getEntityId()).isEqualTo(PROPOSAL_ID);
        assertThat(event.getEntityTitle()).isEqualTo("accepted");
        assertThat(event.getDetails()).isEqualTo(Map.of("decision", "accepted"));
        // статус предложения и его полезную нагрузку журнал не читает
        assertThat(event.getDetails()).doesNotContainKeys("proposal_type", "flow_id", "payload_kind", "conversation_id");
    }

    /** Повторное решение отвечает 409: статус предложения — прежнее решение, и неудача не называется им. */

    @Test
    void streamThatEndedWithErrorIsJournaledAsAFailureWithTheClientsErrorCode() throws Exception {
        begin("POST", "/api/assistant/conversations/{id}/chat/stream", Map.of("id", UUID.randomUUID().toString()));
        ActivityStreamOutcome.failed(request, "validation_error", "message is required");
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ASSISTANT_REQUEST);
        // ответ 200: об исходе хода говорит только терминальная строка потока
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getErrorMessage()).isNull();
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
                new ApiKeyPrincipal(key), null, List.of(new SimpleGrantedAuthority("ROLE_API_KEY"))));

        complete("POST", "/api/external/v1/projects/{projectId}/runs", Map.of("projectId", RUN_ID), 201, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getUserId()).isEqualTo("ci-owner");
        assertThat(event.getOnBehalfOf()).isEqualTo("api_key:gitlab-ci");
        assertThat(event.getAction()).isEqualTo("projects.runs");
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
        // профиль, из которого запустили, назван и тогда, когда объект события — запуск
        assertThat(event.getDetails()).containsEntry("launch_profile_id", SERVER_ID);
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
        assertThat(event.getDetails()).containsEntry("launch_profile_id", SERVER_ID);
    }

    // ---------- создание запуска: один объект и один контекст у всех четырёх маршрутов ----------

    /** Создание и изменение команды — действия администратора: тип административный, как у состава и ролей. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"POST|/api/admin/teams|201|admin.teams.create",
            "PATCH|/api/admin/teams/{teamId}|200|admin.teams.update"})
    void teamDefinitionChangesAreAdministrativeActions(String method, String pattern, int status, String action)
            throws Exception {
        begin(method, pattern, Map.of("teamId", "team-1"));
        ActivityResponseFacts.capture(request, Map.of("id", "team-1"));
        finish(status, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo("team");
    }

    /** Отметки «запрос дошёл до контроллера» нет (его отклонил перехватчик позже неё), а ответ успешный: метод не выполнялся — действия нет. */
    @Test
    void successfulRequestThatNeverReachedTheControllerMethodIsNotAnAction() throws Exception {
        begin("POST", "/api/projects", Map.of(), false);
        finish(201, null, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    /** До метода запрос не дошёл, потому неудачен (тело не прошло проверку): неудача остаётся в журнале. */
    @Test
    void requestRejectedBeforeTheControllerMethodIsRecordedAsFailure() throws Exception {
        begin("POST", "/api/projects", Map.of(), false);
        finish(400, null, DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("projects.create");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
    }

    /** Контроллер, который журнал не ведёт (аннотация disabled): ни успех, ни неудача не записываются. */
    @Test
    void controllerThatOptsOutOfTheJournalLeavesNoEvent() throws Exception {
        begin("POST", "/api/projects", Map.of(), false);
        HandlerMethod optedOut = new HandlerMethod(new NotJournaledController(),
                NotJournaledController.class.getMethod("call"));
        UserActivityHttpInterceptor.HANDLER_REACHED.preHandle(request, response, optedOut);

        response.setStatus(500);
        interceptor.afterCompletion(request, response, optedOut, new IllegalStateException("boom"));

        verify(recorder, never()).recordAfterRequest(any());
    }

    /** Отказ в доступе записывается и на контроллере вне журнала: его источник — система безопасности. */
    @Test
    void denialIsRecordedEvenForAControllerOutsideTheJournal() throws Exception {
        begin("GET", "/api/projects/{id}", Map.of("id", PROJECT_ID), false);
        HandlerMethod outside = new HandlerMethod(new Object(), Object.class.getMethod("toString"));
        response.setStatus(403);
        interceptor.afterCompletion(request, response, outside, new ForbiddenException("no access"));

        assertThat(lastRecorded(1).getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
    }

    @ActivityJournal(disabled = true)
    static class NotJournaledController {

        public void call() {
        }
    }

    // ---------- одно решение на запрос: аннотация метода и исход проверки связи ----------

    /** Контроллер журнала, один метод которого помечен «не записывать». */
    @ActivityJournal
    static class PartlyJournaledController {

        public void create() {
        }

        @ActivityJournal(disabled = true)
        public void excluded() {
        }
    }

    private static HandlerMethod method(String name) throws Exception {
        return new HandlerMethod(new PartlyJournaledController(), PartlyJournaledController.class.getMethod(name));
    }

    /** Аннотация на методе — первое правило: вызов помеченного метода журнал не пишет, хотя правило маршрута — изменение. */
    @Test
    void methodMarkedNotJournaledLeavesNoEventWhateverTheRouteRuleSays() throws Exception {
        begin("POST", "/api/projects", Map.of(), method("excluded"), null);
        response.setStatus(201);

        interceptor.afterCompletion(request, response, method("excluded"), null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    /** Аннотированный GET из списка просмотров просмотром не становится. */
    @Test
    void annotatedViewOfTheJournalLeavesNoEvent() throws Exception {
        begin("GET", "/api/projects/{id}", Map.of("id", PROJECT_ID), method("excluded"), null);
        response.setStatus(200);

        interceptor.afterCompletion(request, response, method("excluded"), null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    /** Метод того же контроллера без аннотации записывается — стандартным событием изменения для новой команды. */
    @Test
    void unmarkedMethodOfTheSameControllerIsJournaledWithTheStandardEvent() throws Exception {
        begin("POST", "/api/projects/{id}/new-command", Map.of("id", PROJECT_ID), method("create"), null);
        response.setStatus(201);

        interceptor.afterCompletion(request, response, method("create"), null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo("projects.new_command");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
    }

    /** Тело ответа проверки связи: исход — {@code ok}, причина отказа — код и текст, которого в журнале быть не должно. */
    record ConnectionOutcome(boolean ok, String code, String message) {
    }

    private static final String CONNECTION_TEST = "/api/projects/{projectId}/external-gates/adapters/{id}/test-connection";
    private static final String CONNECTION_ACTION = "projects.external_gates.adapters.test_connection";
    private static final Map<String, String> ADAPTER = Map.of("projectId", PROJECT_ID, "id", SERVER_ID);

    /** Успешная проверка связи — событие изменения с успехом; код причины не нужен. */
    @Test
    void successfulConnectionCheckIsJournaledAsSuccess() throws Exception {
        begin("POST", CONNECTION_TEST, ADAPTER);
        ActivityResponseFacts.capture(request, new ConnectionOutcome(true, "OK", "Connected"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo(CONNECTION_ACTION);
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getErrorCode()).isNull();
    }

    /** Отказ адаптера пришёл с ответом 200: событие — неудача с разрешённым кодом причины и без текста отказа. */
    @Test
    void failedConnectionCheckWithHttp200IsAJournalFailureWithTheAllowedCodeOnly() throws Exception {
        begin("POST", CONNECTION_TEST, ADAPTER);
        ActivityResponseFacts.capture(request, new ConnectionOutcome(false, "UNREACHABLE", "http://10.0.0.7:8080 refused"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo(CONNECTION_ACTION);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("UNREACHABLE");
        assertThat(event.getContext().statusCode()).isEqualTo(200);
        assertThat(event.toString()).doesNotContain("10.0.0.7").doesNotContain("refused");
    }

    /** Незнакомый код причины в журнал не попадает: отказ читается как «связь не установилась». */
    @Test
    void unknownConnectionCheckCodeIsNotStored() throws Exception {
        begin("POST", CONNECTION_TEST, ADAPTER);
        ActivityResponseFacts.capture(request, new ConnectionOutcome(false, "token-abcdef123456", "secret"));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("CONNECTION_FAILED");
        assertThat(event.toString()).doesNotContain("abcdef123456").doesNotContain("secret");
    }

    /** Тело исход не назвало: по одному коду 200 исход не различить — событие не пишется. */
    @Test
    void connectionCheckWhoseOutcomeTheBodyDidNotNameIsNotJournaledOn200() throws Exception {
        complete("POST", CONNECTION_TEST, ADAPTER, 200, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    /** Отказ самого запроса (не адаптера) — обычная неудача изменения, как у всякой иной команды. */
    @Test
    void failedConnectionCheckRequestIsAnOrdinaryFailure() throws Exception {
        complete("POST", CONNECTION_TEST, ADAPTER, 500, new IllegalStateException("config rejected"));

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo(CONNECTION_ACTION);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getContext().statusCode()).isEqualTo(500);
        assertThat(event.getErrorMessage()).isNull();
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

    // ---------- создание запуска: один объект и один контекст у всех четырёх маршрутов ----------

    private static final String FLOW = "feature-to-pr@0.3";

    /** Все четыре маршрута создания запуска пишут запуск: объект — из ответа, контекст — из пути и тела. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/runs|runs.create",
            "POST|/api/projects/{projectId}/runs|projects.runs",
            "POST|/api/projects/{projectId}/launch-profiles/{profileId}/runs|projects.launch_profiles.runs",
            "POST|/api/external/v1/runs/launch|runs.launch.create"})
    void everyRunCreationRouteWritesTheRunWithItsProject(String method, String pattern, String action)
            throws Exception {
        begin(method, pattern, runCreationVariables(pattern));
        ActivityResponseFacts.capture(request, new Created(RUN_ID));
        finish(201, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
        assertThat(event.getProjectId()).isEqualTo(pattern.contains("{projectId}") ? UUID.fromString(PROJECT_ID) : null);
        assertThat(event.getEntityTitle()).isNull();
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        // строку созданного запуска журнал не читает: источник, ветки и статус в событие не попадают
        assertThat(event.getDetails()).doesNotContainKeys("launch_source", "status", "run_id", "target_branch", "flow");
    }

    /** Неудачное создание: запуска нет, справочник не назовёт ни проект, ни сценарий — их называет попытка. */
    @Test
    void failedRunCreationKeepsTheAttemptedContextAndNamesTheProjectAndTheFlow() throws Exception {
        begin("POST", "/api/runs", Map.of());
        ActivityRequestFacts.remember(request, Map.of("project_id", PROJECT_ID, "flow_canonical_name", FLOW,
                "ai_session_mode", "isolated_attempt_sessions"));
        finish(400, new ValidationException("No worker available"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("runs.create");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isNull();
        assertThat(event.getEntityTitle()).isEqualTo(FLOW);
        assertThat(event.getProjectId()).isEqualTo(UUID.fromString(PROJECT_ID));
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        // источник — по маршруту и режиму отладки в теле (то же правило, что в контроллере создания)
        assertThat(event.getDetails()).containsEntry("launch_source", "run_console")
                .containsEntry("flow_canonical_name", FLOW).containsEntry("project_id", PROJECT_ID)
                .containsEntry("ai_session_mode", "isolated_attempt_sessions")
                .doesNotContainKeys("run_id", "status", "target_branch");
    }

    @Test
    void failedRunCreationInDebugModeIsAnAttemptOfTheFlowDebugger() throws Exception {
        begin("POST", "/api/runs", Map.of());
        ActivityRequestFacts.remember(request, Map.of("debug_mode", true));
        finish(400, new ValidationException("project_id is required"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        assertThat(lastRecorded(1).getDetails()).containsEntry("launch_source", "flow_debugger");
    }

    @Test
    void failedExternalLaunchKeepsTheLaunchSourceOfTheExternalApi() throws Exception {
        begin("POST", "/api/external/v1/runs/launch", Map.of());
        finish(400, new ValidationException("flow_canonical_name is required"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        assertThat(lastRecorded(1).getDetails()).containsEntry("launch_source", "external_api");
    }

    @Test
    void failedLaunchFromAProfileIsAnAttemptOfTheProductUi() throws Exception {
        complete("POST", "/api/projects/{projectId}/launch-profiles/{profileId}/runs",
                Map.of("projectId", PROJECT_ID, "profileId", SERVER_ID), 404,
                new ru.hgd.sdlc.domain.shared.NotFoundException("Launch profile not found"),
                DispatcherServlet.EXCEPTION_ATTRIBUTE);

        assertThat(lastRecorded(1).getDetails()).containsEntry("launch_source", "product_ui")
                .containsEntry("launch_profile_id", SERVER_ID);
    }

    /** Строку созданного запуска прочитать не удалось: событие остаётся с тем, что назвало тело. */

    // ---------- факты тела: идентификаторы и режимы, которые запрос назвал сам ----------

    @Test
    void rejectedChangeOfATrackedEntityCarriesWhatTheBodyNamed() throws Exception {
        begin("PATCH", "/api/run-schedules/{scheduleId}", Map.of("scheduleId", RUN_ID));
        ActivityRequestFacts.remember(request, Map.of("project_id", PROJECT_ID, "flow_canonical_name", FLOW));
        finish(409, new ConflictException("resource_version mismatch"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        // контекст отказа — идентификаторы тела и путь
        assertThat(lastRecorded(1).getDetails()).containsEntry("project_id", PROJECT_ID).containsEntry("flow_canonical_name", FLOW);
    }

    @Test
    void requestThatLeftAFactForTheJournalCarriesIt() throws Exception {
        begin("POST", "/api/projects/{projectId}/webhooks/outbound/{id}/resume", Map.of("projectId", PROJECT_ID, "id", SERVER_ID));
        // службе известно, что запуск повторно поставлен в очередь
        ActivityRequestDetails.add(request, Map.of("resumed_count", 3));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("projects.webhooks.outbound.resume");
        assertThat(event.getDetails()).isEqualTo(Map.of("resumed_count", 3));
    }

    /** Проверка агента написания кода — команда без сущности: объект события — раздел настроек. */
    @Test
    void settingsCommandThatChangedNoSettingIsStillWritten() throws Exception {
        complete("POST", "/api/settings/coding-agent/check", Map.of(), 202, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(event.getAction()).isEqualTo("settings.coding_agent.check.create");
        assertThat(event.getContext().statusCode()).isEqualTo(202);
    }

    /** Журнал не сравнивает состояния: успешный запрос изменения пишется и тогда, когда служба ничего не оставила. */
    @Test
    void requestThatLeftNoFactForTheJournalIsStillWritten() throws Exception {
        complete("POST", "/api/projects/{projectId}/webhooks/outbound/{id}/resume", Map.of("projectId", PROJECT_ID, "id", SERVER_ID), 200, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("projects.webhooks.outbound.resume");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getDetails()).isEmpty();
    }

    // ---------- имена действий не утверждают того, чего не было ----------

    @Test
    void projectDeletionKeepsItsContractNameAndSaysThatItArchived() throws Exception {
        complete("DELETE", "/api/projects/{projectId}", Map.of("projectId", PROJECT_ID), 204, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("projects.delete");
        assertThat(event.getDetails()).containsEntry("effect", "archive");
    }

    @Test
    void failedProjectDeletionClaimsNoEffect() throws Exception {
        complete("DELETE", "/api/projects/{projectId}", Map.of("projectId", PROJECT_ID), 409,
                new ConflictException("project is busy"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        assertThat(lastRecorded(1).getAction()).isEqualTo("projects.delete");
        assertThat(lastRecorded(1).getDetails()).doesNotContainKey("effect");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "PUT|projects.publication_templates.update", "DELETE|projects.publication_templates.reset"})
    void savingAndResettingPublicationTemplatesAreNamedApart(String method, String action) throws Exception {
        complete(method, "/api/projects/{projectId}/publication-templates", Map.of("projectId", PROJECT_ID), 204, null);

        assertThat(lastRecorded(1).getAction()).isEqualTo(action);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"200|SUCCESS", "400|FAILURE"})
    void runPurgeIsANamedOperationNotACreation(int status, String result) throws Exception {
        complete("POST", "/api/runs/purge", Map.of(), status,
                status >= 400 ? new ValidationException("delete_before is required") : null,
                status >= 400 ? DispatcherServlet.EXCEPTION_ATTRIBUTE : null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getAction()).isEqualTo("runs.purge");
        assertThat(event.getResult().name()).isEqualTo(result);
    }

    @Test
    void failedTokenRotationIsNotACreation() throws Exception {
        complete("POST", "/api/projects/{projectId}/external-gates/adapters/{adapterId}/callback-token/rotate",
                Map.of("projectId", PROJECT_ID, "adapterId", "jenkins@1"), 409,
                new ConflictException("adapter is busy"), DispatcherServlet.EXCEPTION_ATTRIBUTE);

        assertThat(lastRecorded(1).getAction()).isEqualTo("projects.external_gates.adapters.callback_token.rotate");
    }

    // ---------- просмотры: чем задан показанный объект ----------

    /** Какие записи показаны — идентификаторами; параметры запроса называет запрос. */
    @Test
    void fileViewNamesTheFileAndAnotherFileIsAnotherView() throws Exception {
        request.setParameter("path", "docs/CLAUDE.md");
        begin("GET", "/api/runs/{runId}/file", Map.of("runId", RUN_ID));
        finish(200, null, null);
        request.setParameter("path", "docs/README.md");
        begin("GET", "/api/runs/{runId}/file", Map.of("runId", RUN_ID));
        finish(200, null, null);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).recordAfterRequest(events.capture());
        assertThat(events.getAllValues()).allSatisfy(event -> {
            assertThat(String.valueOf(event.getDetails())).doesNotContain("docs/CLAUDE.md").doesNotContain("docs/README.md");
            assertThat(event.getType()).isEqualTo(UserActivityType.USER_VIEW);
            assertThat(event.getEntityId()).isEqualTo(RUN_ID);
            assertThat(event.getDetails()).containsEntry("run_id", RUN_ID).containsEntry("view_kind", "log");
        });
    }

    /** У вложенного маршрута последняя переменная — не запуск: запуск назван по шаблону пути. */
    @Test
    void nestedRouteNamesTheRunByThePatternNotByTheLastVariable() throws Exception {
        // порядок ключей в карте переменных не гарантирован
        Map<String, String> variables = Map.of("caseId", "case-1", "evaluationId", "eval-1", "id", RUN_ID);
        begin("GET", "/api/benchmark/runs/{id}/cases/{caseId}/evaluations/{evaluationId}/log", variables);
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID);
        assertThat(event.getDetails()).containsEntry("run_id", RUN_ID).containsEntry("case_id", "case-1")
                .containsEntry("evaluation_id", "eval-1");
        // название и проект — по запуску
    }

    @Test
    void auditEventViewNamesTheEventInsideTheRun() throws Exception {
        complete("GET", "/api/runs/{runId}/audit/{eventId}", Map.of("runId", RUN_ID, "eventId", SERVER_ID), 200, null);

        assertThat(lastRecorded(1).getEntityId()).isEqualTo(RUN_ID);
        assertThat(lastRecorded(1).getDetails()).containsEntry("run_id", RUN_ID).containsEntry("event_id", SERVER_ID);
    }

    // ---------- чтение журнала: окно и отпечаток поиска ----------

    @Test
    void journalAccessNamesTheWindowOfThePageAndTheFingerprintOfTheSearch() throws Exception {
        request.setParameter("page", "2");
        request.setParameter("size", "50");
        request.setParameter("q", "alice");
        begin("GET", "/api/user-activity", Map.of());
        ActivityResponseFacts.capture(request, new JournalPage(List.of(new JournalRow(41), new JournalRow(42)), 1234L));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.JOURNAL_ACCESSED);
        assertThat(event.getDetails()).containsEntry("page", 2L).containsEntry("size", 50L).containsEntry("total", 1234L)
                .containsEntry("next_page", true).containsEntry("q_length", 5);
        assertThat((String) event.getDetails().get("q_hash")).matches("[0-9a-f]{16}");
        assertThat(event.getDetails()).doesNotContainKey("q");
    }

    @Test
    void identicalSearchesGiveIdenticalFingerprintsAndDifferentSearchesDoNot() throws Exception {
        // один экземпляр журнала — один ключ отпечатка
        UserActivityRecorder own = mock(UserActivityRecorder.class);
        UserActivityHttpInterceptor journal = journal(own, properties);

        searchFingerprint(journal, "alice");
        searchFingerprint(journal, "alice");
        searchFingerprint(journal, "bob");
        searchFingerprint(journal, "carol");

        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(own, times(4)).recordAfterRequest(captor.capture());
        List<String> hashes = captor.getAllValues().stream()
                .map(event -> (String) event.getDetails().get("q_hash")).toList();
        assertThat(hashes.get(0)).hasSize(16).matches("[0-9a-f]{16}").isEqualTo(hashes.get(1));
        // другой текст, в том числе той же длины, — другой отпечаток
        assertThat(hashes.get(2)).isNotEqualTo(hashes.get(0));
        assertThat(hashes.get(3)).isNotEqualTo(hashes.get(0));
    }

    /** Чтение по курсору: номер строки, с которой продолжили, — числом; сама строка курсора в журнале не хранится. */
    @Test
    void journalAccessContinuedByCursorNamesTheSequenceNotTheCursor() throws Exception {
        String cursor = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("2026-01-01T10:00:00.123Z|98765".getBytes(StandardCharsets.UTF_8));
        request.setParameter("cursor", cursor);
        request.setParameter("limit", "20");
        begin("GET", "/api/user-activity", Map.of());
        ActivityResponseFacts.capture(request, new JournalPage(List.of(new JournalRow(41)), null));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getDetails()).containsEntry("cursor_seq", 98765L).containsEntry("limit", 20L).containsEntry("next_page", true)
                .doesNotContainKeys("cursor", "page", "total");
        assertThat(String.valueOf(event.getDetails())).doesNotContain(cursor);
    }

    /** Чтение вне списка просмотров — списки, опрашиваемое состояние, подписка — события не оставляет. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/settings/mcp-servers", "/api/runtime/server-state/workers", "/api/runs/{runId}",
            "/api/runs/{runId}/nodes/{nodeExecutionId}/log", "/api/events/runs", "/api/projects"})
    void readOutsideTheViewListLeavesNoViewEvent(String pattern) throws Exception {
        complete("GET", pattern, Map.of("runId", RUN_ID, "nodeExecutionId", "n-1"), 200, null);

        verify(recorder, never()).recordAfterRequest(any());
    }

    /** Комментарий тела журнала не читает: ни совет, ни перехватчик. */
    @Test
    void commentOfTheBodyIsNotJournaled() throws Exception {
        pipeline(new RunsCancelledThroughConverter())
                .perform(cancel(MediaType.APPLICATION_JSON, "{\"comment\":\"wrong branch\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertThat(lastRecorded(1).getDetails()).doesNotContainKeys("comment", "reason");
    }

    /** Показанный объект задают только идентификаторы, числа и слова перечислений; путь и поиск — не текст. */
    @Test
    void viewKeepsOnlyAllowedQueryValues() throws Exception {
        request.setParameter("node_id", "n-1");
        request.setParameter("path", "src/Main.java");
        request.setParameter("q", "hunter2-canary");
        request.setParameter("lines", "200");
        request.setParameter("status", "FAILED");
        begin("GET", "/api/runs/{runId}/file/raw", Map.of("runId", RUN_ID));
        finish(200, null, null);

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getDetails().get("query"))
                .isEqualTo(Map.of("node_id", "n-1", "q_length", 14, "lines", 200L, "status", "FAILED"));
        assertThat(String.valueOf(event.getDetails())).doesNotContain("Main.java").doesNotContain("hunter2");
    }

    private UserActivityHttpInterceptor journal(UserActivityRecorder own, AuditUserActivityProperties withProperties) {
        return new UserActivityHttpInterceptor(own, sanitizer, withProperties, contextAdapter,
                new AccessDeniedRecorder(own, sanitizer, contextAdapter));
    }

    /** Читает журнал с поисковой строкой через заданный экземпляр. */
    private void searchFingerprint(UserActivityHttpInterceptor journal, String search) throws Exception {
        MockHttpServletRequest ownRequest = new MockHttpServletRequest();
        ownRequest.setMethod("GET");
        ownRequest.setParameter("q", search);
        ownRequest.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/user-activity");
        MockHttpServletResponse ownResponse = new MockHttpServletResponse();
        ownResponse.setStatus(200);
        journal.preHandle(ownRequest, ownResponse, handler);
        // как отметка «запрос дошёл до контроллера» — последним перехватчиком цепочки
        UserActivityHttpInterceptor.HANDLER_REACHED.preHandle(ownRequest, ownResponse, handler);
        journal.afterCompletion(ownRequest, ownResponse, handler, null);
    }

    // ---------- вопрос ассистенту через настоящий конвейер ----------

    /** Настоящий конвейер: тело читает конвертер, advice снимает параметры хода, перехватчик пишет событие. */
    @Test
    void assistantQuestionCarriesTheScreenAndItsObjectsButNotTheMessage() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AssistantChat())
                .setControllerAdvice(new ActivityDecisionBodyAdvice())
                // как в роли: перехватчик журнала первым, отметка «дошёл до контроллера» — последней
                .addInterceptors(interceptor, UserActivityHttpInterceptor.HANDLER_REACHED)
                .build();

        mvc.perform(MockMvcRequestBuilders.post("/api/assistant/conversations/" + UUID.randomUUID() + "/chat")
                        .contentType("application/json")
                        .content("{\"message\":\"canary question text\",\"ui\":{\"screen\":\"RUN_CONSOLE\",\"mode\":\"edit\"},"
                                + "\"entity_ids\":[{\"type\":\"RUN\",\"id\":\"" + RUN_ID + "\"},"
                                + "{\"type\":\"GATE\",\"id\":\"" + GATE_ID + "\"}],"
                                + "\"changes\":[{\"currentYaml\":\"canary-yaml\"}],\"model\":\"model-x\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        UserActivityRecord event = lastRecorded(1);
        assertThat(event.getType()).isEqualTo(UserActivityType.ASSISTANT_REQUEST);
        assertThat(event.getDetails()).containsEntry("screen", "RUN_CONSOLE").doesNotContainKeys("ui_mode", "model")
                .containsEntry("entity_ids", List.of("RUN:" + RUN_ID, "GATE:" + GATE_ID))
                .containsEntry("entity_types", List.of("RUN", "GATE"))
                .containsEntry("message_chars", 20).containsEntry("changes_number", 1).containsEntry("stream", false);
        // вопрос и черновик редактора — содержимое
        assertThat(String.valueOf(event.getDetails())).doesNotContain("canary question text").doesNotContain("canary-yaml");
    }

    @RestController
    static class AssistantChat {

        @PostMapping("/api/assistant/conversations/{id}/chat")
        public Reply chat(@PathVariable UUID id, @RequestBody ChatContext context) {
            return new Reply("done");
        }
    }

    record Reply(String reply) {
    }

    // ---------- тело запроса через настоящий конвейер ----------

    /** Контроллер отмены с необязательным аргументом тела: тело читает конвертер, журнал его текст не читает. */
    @RestController
    static class RunsCancelledThroughConverter {

        @PostMapping("/api/runs/{runId}/cancel")
        public Map<String, Object> cancel(@PathVariable UUID runId,
                                          @RequestBody(required = false) Map<String, Object> body) {
            return Map.of("comment", body == null ? "" : body.getOrDefault("comment", ""));
        }
    }

    /** Отмена запуска с телом (тип может быть не задан) или без него. */
    private static MockHttpServletRequestBuilder cancel(MediaType contentType, String body) {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post("/api/runs/" + RUN_ID + "/cancel");
        return contentType == null ? request : request.contentType(contentType).content(body);
    }

    /** Настоящий конвейер с советом тела и перехватчиком. */
    private MockMvc pipeline(Object controller) {
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ActivityDecisionBodyAdvice())
                // как в роли: перехватчик журнала первым, отметка «дошёл до контроллера» — последней
                .addInterceptors(interceptor, UserActivityHttpInterceptor.HANDLER_REACHED)
                .build();
    }

    // ---------- вспомогательные ----------

    /** Строка созданного запуска: то, что о запуске знает только хранилище запусков. */

    private static Map<String, String> runCreationVariables(String pattern) {
        Map<String, String> variables = new LinkedHashMap<>();
        if (pattern.contains("{projectId}")) {
            variables.put("projectId", PROJECT_ID);
        }
        if (pattern.contains("{profileId}")) {
            variables.put("profileId", SERVER_ID);
        }
        return variables;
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
        begin(method, pattern, variables, true);
    }

    private void begin(String method, String pattern, Map<String, String> variables, boolean invoked)
            throws Exception {
        prepare(method, pattern, variables, null);
        interceptor.preHandle(request, response, handler);
        // как отметка «запрос дошёл до контроллера» — последним перехватчиком цепочки
        if (invoked) {
            UserActivityHttpInterceptor.HANDLER_REACHED.preHandle(request, response, handler);
        }
    }

    /** С заданным обработчиком и ключом идемпотентности в заголовке — как их видит перехватчик до контроллера. */
    private void begin(String method, String pattern, Map<String, String> variables, HandlerMethod of, String key)
            throws Exception {
        begin(method, pattern, variables, of, key, false);
    }

    /** То же; {@code replayed} — идемпотентный совет уже пометил запрос повтором команды. */
    private void begin(String method, String pattern, Map<String, String> variables, HandlerMethod of, String key,
                       boolean replayed) throws Exception {
        prepare(method, pattern, variables, key);
        if (replayed) {
            // как идемпотентный совет контрольной плоскости до вызова метода контроллера
            request.setAttribute(REPLAYED, Boolean.TRUE);
        }
        interceptor.preHandle(request, response, of);
        // как отметка «запрос дошёл до контроллера» — последним перехватчиком цепочки
        UserActivityHttpInterceptor.HANDLER_REACHED.preHandle(request, response, of);
    }

    private void prepare(String method, String pattern, Map<String, String> variables, String key) {
        request.setRequestURI("/api/x");
        request.setMethod(method);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, variables);
        if (key != null) {
            request.addHeader("Idempotency-Key", key);
        }
        response = new MockHttpServletResponse();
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

    record JournalPage(List<JournalRow> items, Long total) {
    }
    record WorkersState(List<Created> workers) {
    }


    private static User user(String username, String displayName) {
        return User.builder().id(UUID.randomUUID()).username(username).displayName(displayName)
                .enabled(true).globalRole(GlobalRole.ADMIN).build();
    }
}
