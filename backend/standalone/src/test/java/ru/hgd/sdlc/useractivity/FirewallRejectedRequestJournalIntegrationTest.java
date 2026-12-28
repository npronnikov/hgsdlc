package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Запросы, которые отклоняет межсетевой экран security-цепочки, идут через настоящую цепочку:
 * ответ клиенту прежний, а в журнале остаётся отказ с адресом и стабильным кодом (без текста причины) —
 * без владельца: сессию по предъявленной строке журнал не ищет.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FirewallRejectedRequestJournalIntegrationTest {

    private static final String REJECTED_CODE = "request_rejected";
    private static final String USER_AGENT = "path-probe/1.0";
    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    /** Обходная запись пути и служебные символы в адресе — то, что экран отбрасывает до аутентификации. */
    private static final List<String> REJECTED_PATHS = List.of(
            "/api/admin/users/../admin/users",
            "/api/admin/users/%2e%2e/admin/users",
            "/api/admin/users/..%2fadmin/users",
            "/api/admin/./users",
            "/api//admin/users",
            "/api/admin/users;x=1",
            "/api/admin\\users");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    // каждый путь — со своего адреса: у каждого запроса своё окно слияния, и строка остаётся одна на запрос
    @Test
    void rejectedRequestOfASignedInUserIsJournaledWithoutAnOwner() throws Exception {
        String token = login("admin");
        for (int probe = 0; probe < REJECTED_PATHS.size(); probe++) {
            String path = REJECTED_PATHS.get(probe);
            mockMvc.perform(get("/api/admin/users").with(rawPath(path)).with(address("203.0.113." + (probe + 1)))
                            .header("Authorization", "Bearer " + token).header("User-Agent", USER_AGENT))
                    .andExpect(status().isBadRequest());
        }

        List<UserActivityEventEntity> events = awaitRejected(REJECTED_PATHS.size());
        assertThat(events).extracting(UserActivityEventEntity::getHttpPath)
                .containsExactlyInAnyOrderElementsOf(REJECTED_PATHS);
        for (UserActivityEventEntity event : events) {
            // экран сработал до аутентификации: сессию по предъявленной строке журнал не ищет — отказ без владельца
            assertThat(event.getUserId()).isEqualTo("anonymous");
            assertThat(event.getAction()).isEqualTo("http.get");
            assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
            assertThat(event.getErrorCode()).isEqualTo(REJECTED_CODE);
            assertThat(event.getHttpMethod()).isEqualTo("GET");
            assertThat(event.getStatusCode()).isEqualTo(400);
            assertThat(event.getIp()).isNotBlank();
            assertThat(event.getUserAgent()).isEqualTo(USER_AGENT);
            assertThat(event.getErrorMessage()).isNull();
            JsonNode details = objectMapper.readTree(event.getDetailsJson());
            assertThat(details.path("resource").asText()).isEqualTo(event.getHttpPath());
            // текст причины экрана журнал не хранит: отказ назван стабильным кодом
            assertThat(details.has("reason")).isFalse();
            assertThat(details.has("identified_after_rejection")).isFalse();
            assertThat(details.path("scope").asText()).isEqualTo("request_filter");
            assertThat(event.getSessionId()).isNull();
            assertThat(event.getAuthMethod()).isNull();
            // сам токен в событии нет
            assertThat(event.getDetailsJson() + event.getErrorMessage() + event.getHttpPath()).doesNotContain(token);
        }
    }

    @Test
    void rejectedRequestWithoutASessionIsJournaledAnonymously() throws Exception {
        mockMvc.perform(get("/api/admin/users").with(rawPath("/api/admin/users;x=1")).with(address("203.0.113.200")))
                .andExpect(status().isBadRequest());

        UserActivityEventEntity event = awaitRejected(1).getFirst();
        assertThat(event.getUserId()).isEqualTo("anonymous");
        assertThat(event.getSessionId()).isNull();
        assertThat(objectMapper.readTree(event.getDetailsJson()).has("identified_after_rejection")).isFalse();
    }

    @Test
    void rejectedAnswerCarriesTheRequestIdOfItsEvent() throws Exception {
        String token = login("admin");

        MvcResult rejected = mockMvc.perform(get("/api/admin/users").with(rawPath("/api/admin/users/../admin/users"))
                        .with(address("203.0.113.90")).header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest()).andReturn();

        // запрос не доходит до перехватчика MVC, но идентификатор запроса клиент получает — как у отказов 403
        assertThat(rejected.getResponse().getHeader("X-Request-Id")).isNotBlank();
        assertThat(awaitRejected(1)).extracting(UserActivityEventEntity::getRequestId)
                .containsExactly(rejected.getResponse().getHeader("X-Request-Id"));
    }

    // ответ на такой запрос — в общем конверте ошибок API, а не стандартная страница ошибки
    @Test
    void rejectedAnswerUsesTheApiErrorEnvelope() throws Exception {
        MvcResult rejected = mockMvc.perform(get("/api/admin/users").with(rawPath("/api/admin/users/../admin/users"))
                        .with(address("203.0.113.91")))
                .andExpect(status().isBadRequest()).andReturn();

        assertThat(rejected.getResponse().getContentType()).startsWith("application/json");
        assertThat(rejected.getResponse().getContentAsString())
                .contains("\"status\":\"error\"")
                .contains("\"code\":\"request_rejected\"")
                .doesNotContain("potentially malicious", "<html");
    }

    @Test
    void requestWithoutHandlerOrWithWrongMethodLeavesNoDeniedEvent() throws Exception {
        String token = login("admin");
        mockMvc.perform(get("/api/admin/no-such-route").header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/auth/login").header("Authorization", "Bearer " + token)).andReturn();

        // отклонённый запрос после них — барьер: очередь записи единая, всё записанное раньше уже в таблице
        mockMvc.perform(get("/api/admin/users").with(rawPath("/api/admin/users/../admin/users"))
                        .with(address("203.0.113.92")).header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        assertThat(awaitRejected(1)).extracting(UserActivityEventEntity::getHttpPath)
                .containsExactly("/api/admin/users/../admin/users");
        assertThat(eventsOf(UserActivityType.ACCESS_DENIED)).hasSize(1);
    }

    /** Запрос с адресом ровно в том виде, в каком его прислал клиент. */
    private static RequestPostProcessor rawPath(String path) {
        return request -> {
            request.setRequestURI(path);
            return request;
        };
    }

    /** Повторы с одного адреса по одной причине сливаются: у каждого сценария свой адрес. */
    private static RequestPostProcessor address(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private String sessionIdOf(String token) {
        return jdbcTemplate.queryForObject("SELECT id FROM sessions WHERE token_hash = ?", UUID.class,
                ru.hgd.sdlc.application.auth.SessionTokenHasher.hash(token)).toString();
    }

    private String login(String username) throws Exception {
        String response = mockMvc.perform(post("/api/auth/login").contentType("application/json")
                        .content("{\"username\":\"%s\",\"password\":\"admin\"}".formatted(username)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).path("data").path("token").asText();
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private List<UserActivityEventEntity> awaitRejected(int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        List<UserActivityEventEntity> found = List.of();
        while (System.nanoTime() < deadline) {
            found = eventsOf(UserActivityType.ACCESS_DENIED).stream()
                    .filter(event -> REJECTED_CODE.equals(event.getErrorCode())).toList();
            if (found.size() == count) {
                return found;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("expected " + count + " journal events with code " + REJECTED_CODE + "; found "
                + found.stream().map(event -> event.getUserId() + " " + event.getHttpPath()).toList());
    }
}
