package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Журнал сервера: единственный эндпоинт — SSE-стрим для операторов платформы. В тестовом
 * профиле {@code logging.file.name=""} (файловое логирование выключено),
 * поэтому базовый тест честно проверяет disabled-путь: стрим отвечает 200 и
 * единственным кадром {@code disabled}. Happy-path SSE — во вложенном классе с
 * переопределённым logging.file.name (в аннотации нужен compile-time constant,
 * поэтому файл под build/): кадры читаются из mock-ответа по образцу
 * AssistantProposalControllerTest.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class AppLogsControllerTest {

    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void streamDisabledEmitsDisabledFrameAndCompletes() throws Exception {
        String token = loginAsAdmin();
        MvcResult result = mockMvc.perform(get("/api/app-logs/stream").param("worker_id", "worker_solo").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        waitForContains(result.getResponse(), "event:disabled");
    }

    @Test
    void streamForbiddenForTeamMember() throws Exception {
        String token = loginAsTeamMember();
        mockMvc.perform(get("/api/app-logs/stream").param("worker_id", "worker_solo").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void streamAvailableToFlowConfigurator() throws Exception {
        String token = loginAsFlowConfigurator(false);
        MvcResult result = mockMvc.perform(get("/api/app-logs/stream").param("worker_id", "worker_solo")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        waitForContains(result.getResponse(), "event:disabled");
    }

    /**
     * Happy-path: {@code logging.file.name} указывает на файл под build/, тики
     * опроса ускорены до 100 мс. SSE идёт через настоящий MVC-async — кадры
     * writer-потока попадают в mock-ответ (паттерн eventsStreamEmitsProposalFrames...
     * из AssistantProposalControllerTest).
     */
    @Nested
    @TestPropertySource(properties = {
            "logging.file.name=" + StreamingHappyPathTest.LOG_FILE,
            "runtime.app-logs.poll-millis=100",
    })
    class StreamingHappyPathTest {

        static final String LOG_FILE = "build/app-logs-stream-test/app.log";

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private ObjectMapper objectMapper;

        @BeforeAll
        static void seedLogFile() throws Exception {
            Path file = Path.of(LOG_FILE).toAbsolutePath();
            Files.createDirectories(file.getParent());
            Files.writeString(file, "app-logs-seed-alpha\napp-logs-seed-beta\n", StandardCharsets.UTF_8);
        }

        @Test
        void streamEmitsSnapshotLogDeltaAndRolloverReset() throws Exception {
            String token = loginAsAdmin();
            MvcResult result = mockMvc.perform(get("/api/app-logs/stream").param("worker_id", "worker_solo")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(request().asyncStarted())
                    .andReturn();
            MockHttpServletResponse response = result.getResponse();

            // первый кадр — снапшот хвоста (клиент заменяет буфер)
            waitForContains(response, "event:snapshot");
            waitForContains(response, "app-logs-seed-beta");

            // дельта: новая строка → кадр log с next_offset
            appendToLog("app-logs-delta-gamma\n");
            waitForContains(response, "event:log");
            waitForContains(response, "app-logs-delta-gamma");
            waitForContains(response, "\"next_offset\"");

            // ролловер: truncate → Files.size < offset → reset со свежим хвостом
            Files.writeString(Path.of(LOG_FILE), "app-logs-after-rollover\n", StandardCharsets.UTF_8);
            waitForContains(response, "event:reset");
            waitForContains(response, "app-logs-after-rollover");
            waitForContains(response, "\"reason\":\"rollover\"");

            // клиент ушёл: async-запрос завершён — poll/heartbeat контроллер снимает
            result.getRequest().getAsyncContext().complete();
        }

        private void appendToLog(String line) throws Exception {
            Files.writeString(Path.of(LOG_FILE), line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }

        private String loginAsAdmin() throws Exception {
            String payload = objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"));
            String response = mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            return objectMapper.readTree(response).path("data").path("token").asText();
        }
    }

    /** Ждёт появления подстроки в буфере mock-ответа (кадры дописывает writer-поток). */
    private void waitForContains(MockHttpServletResponse response, String needle) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            if (sseContent(response).contains(needle)) {
                return;
            }
            Thread.sleep(25);
        }
        assertThat(sseContent(response)).contains(needle);
    }

    private String sseContent(MockHttpServletResponse response) {
        return new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    // ---- helpers (по образцу SettingsControllerTest) ----

    private String loginAsAdmin() throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"));
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response).path("data").path("token").asText();
    }

    private String loginAsTeamMember() throws Exception {
        return loginAsFlowConfigurator(true);
    }

    private String loginAsFlowConfigurator(boolean assignTeamMember) throws Exception {
        String adminToken = loginAsAdmin();
        String username = "app_logs_member_" + Instant.now().toEpochMilli();
        String password = "password123";
        String createBody = objectMapper.writeValueAsString(Map.of(
                "username", username,
                "display_name", "App Logs Team Member",
                "password", password,
                "roles", List.of("FLOW_CONFIGURATOR")
        ));

        String createResponse = mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String userId = objectMapper.readTree(createResponse).path("data").path("id").asText();
        if (assignTeamMember) {
            String updateBody = objectMapper.writeValueAsString(Map.of(
                    "team_role", "TEAM_MEMBER",
                    "team_id", DEFAULT_TEAM_ID
            ));

            mockMvc.perform(patch("/api/admin/users/{userId}", userId)
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(updateBody))
                    .andExpect(status().isOk());
        }

        String payload = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response).path("data").path("token").asText();
    }
}
