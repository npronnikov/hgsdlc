package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Истечение сессии на настоящей схеме и конвейере записи: отметка в строке сессии и событие о
 * истечении пишутся одной транзакцией, поэтому сессия не остаётся отмеченной без события, а запрос
 * с истёкшим токеном и проверка записывают истечение один раз.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SessionExpiryDurabilityIntegrationTest {

    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
    private static final String PASSWORD = "password123";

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
    @Autowired
    private AuthService authService;

    @SpyBean
    private JdbcUserActivityStore store;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @AfterEach
    void storeAcceptsEventsAgain() {
        reset(store);
    }

    @Test
    void rejectedExpiryEventLeavesTheSessionUnmarkedUntilTheStoreAcceptsIt() throws Exception {
        String token = login(newUser(adminToken()), PASSWORD);
        UUID sessionId = sessionIdOf(token);
        Instant expiredAt = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MILLIS);
        expire(token, expiredAt);
        rejectExpiryEvents();

        authService.reportExpiredSessions();

        // событие не принято: отметка откатилась вместе с ним, истечение по-прежнему ждёт записи
        assertThat(reportedAt(sessionId)).isNull();
        assertThat(expiryEventsOf(sessionId)).isEmpty();

        reset(store);
        authService.reportExpiredSessions();

        List<UserActivityEventEntity> events = expiryEventsOf(sessionId);
        assertThat(events).hasSize(1);
        assertThat(reportedAt(sessionId)).isNotNull();
        JsonNode details = objectMapper.readTree(events.get(0).getDetailsJson());
        assertThat(details.path("reported_by").asText()).isEqualTo("sweep");
        assertThat(details.path("expired_at").asText()).isEqualTo(expiredAt.toString());
    }

    @Test
    void requestAndSweepRacingForOneSessionLeaveOneEvent() throws Exception {
        String token = login(newUser(adminToken()), PASSWORD);
        UUID sessionId = sessionIdOf(token);
        expire(token, Instant.now().minusSeconds(60));

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<?>> racers = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                racers.add(pool.submit(() -> authService.authenticateSession(token)));
            }
            racers.add(pool.submit(authService::reportExpiredSessions));
            for (Future<?> racer : racers) {
                racer.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(reportedAt(sessionId)).isNotNull();
        assertThat(expiryEventsOf(sessionId)).hasSize(1);
    }

    /** Хранилище принимает всё, кроме события об истёкшей сессии. */
    private void rejectExpiryEvents() {
        doAnswer(invocation -> {
            List<UserActivityEvent> events = invocation.getArgument(0);
            if ("auth.session.expired".equals(events.get(0).action())) {
                throw new DataAccessResourceFailureException("journal store is down");
            }
            return invocation.callRealMethod();
        }).when(store).appendInCallerTransaction(any());
    }

    private void expire(String token, Instant expiresAt) {
        jdbcTemplate.update("UPDATE sessions SET expires_at = ? WHERE token_hash = ?", Timestamp.from(expiresAt), SessionTokenHasher.hash(token));
    }

    private Timestamp reportedAt(UUID sessionId) {
        return jdbcTemplate.queryForObject("SELECT expired_reported_at FROM sessions WHERE id = ?", Timestamp.class,
                sessionId);
    }

    private UUID sessionIdOf(String token) {
        return jdbcTemplate.queryForObject("SELECT id FROM sessions WHERE token_hash = ?", UUID.class, SessionTokenHasher.hash(token));
    }

    private List<UserActivityEventEntity> expiryEventsOf(UUID sessionId) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(UserActivityType.SESSION_EXPIRED.name()), null, null, null, null, null, null, null, null,
                null), 500).stream()
                .filter(event -> sessionId.toString().equals(event.getSessionId())).toList();
    }

    private String adminToken() throws Exception {
        return login("admin", "admin");
    }

    private String login(String username, String password) throws Exception {
        var result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private String newUser(String adminToken) throws Exception {
        String username = "sd" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "Session Durability User");
        body.put("password", PASSWORD);
        body.put("team_role", "DEV");
        body.put("team_id", DEFAULT_TEAM_ID);
        mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());
        return username;
    }
}
