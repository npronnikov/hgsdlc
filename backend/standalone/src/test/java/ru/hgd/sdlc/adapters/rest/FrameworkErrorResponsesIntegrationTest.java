package ru.hgd.sdlc.adapters.rest;

import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Ошибка, найденная каркасом до метода контроллера (нет параметра, чужой метод, чужой Content-Type),
 * — ошибка клиента, а не сбой сервера: она отвечает своим кодом состояния и обычным телом ошибки,
 * без стека уровня ERROR, а на записываемых маршрутах оставляет строку журнала с тем же кодом.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FrameworkErrorResponsesIntegrationTest {

    private static final String AUTHORIZATION = "Authorization";
    private static final long AWAIT_TIMEOUT_SECONDS = 6;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;

    private final ListAppender<ILoggingEvent> log = new ListAppender<>();

    @BeforeEach
    void captureLogAndClearJournal() {
        log.start();
        rootLogger().addAppender(log);
        jdbcTemplate.update("DELETE FROM user_activity_events");
    }

    @AfterEach
    void releaseLog() {
        rootLogger().detachAppender(log);
        log.stop();
    }

    @Test
    void missingRequestParameterAnswers400() throws Exception {
        String token = adminToken();

        mockMvc.perform(get("/api/runs/" + UUID.randomUUID() + "/diff").header(AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value("Missing required parameter: path"));
    }

    @Test
    void unsupportedMethodAnswers405AndNamesTheAllowedOnes() throws Exception {
        String token = adminToken();

        mockMvc.perform(delete("/api/user-activity").header(AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", containsString("GET")))
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.error.code").value("method_not_allowed"));
        mockMvc.perform(post("/api/projects/zzz-not-a-uuid").header(AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", containsString("PATCH")))
                .andExpect(jsonPath("$.error.code").value("method_not_allowed"));
    }

    @Test
    void invalidUuidPathVariableAnswers400() throws Exception {
        String token = adminToken();

        mockMvc.perform(patch("/api/projects/zzz-not-a-uuid")
                        .header(AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"description\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value("Malformed request body or parameter"));
    }

    @Test
    void unsupportedContentTypeAnswers415() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content("username=admin&password=admin"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.error.code").value("unsupported_media_type"))
                .andExpect(jsonPath("$.error.message").value("Unsupported media type"));
    }

    @Test
    void missingServletPartAnswers400() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PartProbe())
                .setControllerAdvice(new GlobalExceptionHandler(), new ApiResponseBodyAdvice()).build();

        mvc.perform(multipart(HttpMethod.POST, "/api/test/part"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value("Missing required part: file"));
    }

    @Test
    void streamingRouteAnsweringNdjsonIsNotAcceptableForAJsonClient() throws Exception {
        String token = adminToken();

        mockMvc.perform(post("/api/assistant/conversations/" + UUID.randomUUID() + "/chat/stream")
                        .header(AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"hello\"}"))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.error.code").value("not_acceptable"))
                .andExpect(jsonPath("$.error.message").value("Not acceptable"));
    }

    @Test
    void errorsOfTheFrameworkLeaveNoStackTraceAtErrorLevel() throws Exception {
        String token = adminToken();
        missingRequestParameterAnswers400();
        unsupportedMethodAnswers405AndNamesTheAllowedOnes();
        unsupportedContentTypeAnswers415();
        missingServletPartAnswers400();
        streamingRouteAnsweringNdjsonIsNotAcceptableForAJsonClient();
        // в Accept нет ни NDJSON, ни JSON: тело ошибки всё равно доходит до клиента
        mockMvc.perform(post("/api/assistant/conversations/" + UUID.randomUUID() + "/chat/stream")
                        .header(AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content("{\"message\":\"hello\"}"))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error.code").value("not_acceptable"));

        assertThat(log.list).filteredOn(event -> event.getLevel() == Level.ERROR)
                .noneMatch(event -> event.getThrowableProxy() != null);
    }

    @Test
    void failuresOnJournaledRoutesLeaveARowWithTheAnsweredStatus() throws Exception {
        String token = adminToken();
        String bait = "secret-value-" + UUID.randomUUID().toString().substring(0, 8);

        mockMvc.perform(delete("/api/settings/mcp-servers/" + UUID.randomUUID()).header(AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/admin/users")
                        .header(AUTHORIZATION, "Bearer " + token)
                        .contentType("text/plain; note=" + bait)
                        .content("{\"username\":\"nobody\"}"))
                .andExpect(status().isUnsupportedMediaType());
        // метод отработал, но ответ такого типа клиент не примет
        mockMvc.perform(post("/api/assistant/conversations")
                        .header(AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_PLAIN)
                        .content("{\"context_key\":\"overview\"}"))
                .andExpect(status().isNotAcceptable());

        UserActivityEventEntity missingParameter = awaitEvent("settings.mcp_servers.delete");
        assertThat(missingParameter.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(missingParameter.getStatusCode()).isEqualTo(400);
        assertThat(missingParameter.getErrorCode()).isEqualTo("validation_error");
        assertThat(missingParameter.getErrorMessage()).isEqualTo("Missing required parameter: resource_version");

        UserActivityEventEntity wrongContentType = awaitEvent("admin.users.create");
        assertThat(wrongContentType.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(wrongContentType.getStatusCode()).isEqualTo(415);
        assertThat(wrongContentType.getErrorCode()).isEqualTo("unsupported_media_type");
        // отклонённое значение запроса (Content-Type) не попадает в журнал
        assertThat(wrongContentType.getErrorMessage()).isEqualTo("Unsupported media type").doesNotContain(bait);

        UserActivityEventEntity notAcceptable = awaitEvent("assistant.conversations.create");
        assertThat(notAcceptable.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(notAcceptable.getStatusCode()).isEqualTo(406);
        assertThat(notAcceptable.getErrorCode()).isEqualTo("not_acceptable");
        assertThat(notAcceptable.getErrorMessage()).isEqualTo("Not acceptable");
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"admin\"}")).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private UserActivityEventEntity awaitEvent(String action) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : activityRepository.findEvents(new UserActivityEventFilter(
                    null, null, null, null, null, null, null, null, null, null, null), 200)) {
                if (action.equals(event.getAction())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no journal event " + action);
        return null;
    }

    private static Logger rootLogger() {
        return (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    }

    @RestController
    static class PartProbe {
        @PostMapping("/api/test/part")
        public String part(@RequestPart("file") MultipartFile file) {
            return "ok";
        }
    }
}
