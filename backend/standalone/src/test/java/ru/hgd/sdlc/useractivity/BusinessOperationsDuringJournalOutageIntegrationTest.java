package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Недоступное хранилище журнала не касается бизнес-операций: вход, управление учётными записями
 * и срок хранения журнала выполняются как обычно, пока хранилище не принимает запись, а их события
 * ждут в очереди писателя и доходят до журнала, как только оно снова принимает.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FaultyJournalStore.Configuration.class)
class BusinessOperationsDuringJournalOutageIntegrationTest {

    private static final String LOGIN_BODY = "{\"username\":\"admin\",\"password\":\"admin\"}";
    private static final long AWAIT_TIMEOUT_SECONDS = 20;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private FaultyJournalStore store;

    @AfterEach
    void storeAcceptsEventsAgain() {
        store.acceptEverything();
        // срок хранения категории возвращаем к умолчанию: контекст общий с другими тестами
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.assistant%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void operationsSucceedWhileTheJournalStoreIsDownAndAreJournaledAfterRecovery() throws Exception {
            assertOperationsSucceedWhileTheJournalStoreIsDownAndAreJournaledAfterRecovery();
    }

    private void assertOperationsSucceedWhileTheJournalStoreIsDownAndAreJournaledAfterRecovery() throws Exception {
        long sessionsBefore = sessions();
        Instant startedAt = Instant.now();
        String username = "ua." + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        store.rejectEverything();

        // вход не зависит от журнала: сессия создана и ответ прежний
        String token = loginToken();
        assertThat(sessions()).isEqualTo(sessionsBefore + 1);

        mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"password123\","
                                + "\"display_name\":\"Outage\",\"global_role\":\"ADMIN\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(patch("/api/settings/user-activity/assistant").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"retention_days\":45}"))
                .andExpect(status().isOk());
        // операции выполнены
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM users WHERE username = ?", Long.class, username))
                .isEqualTo(1);

        // писатель уже пытался записать события и ждёт хранилища: в журнале их нет
        awaitDeliveryFailing();
        assertThat(deliveredSince(UserActivityType.LOGIN, startedAt)).isEmpty();
        assertThat(deliveredSince(UserActivityType.ADMIN_USER_CHANGED, startedAt)).isEmpty();

        // хранилище снова принимает события: ждавшие события дописаны
        store.acceptEverything();
        JournalProbe.enqueue(writer);
        awaitDelivered(UserActivityType.LOGIN, startedAt);
        awaitDelivered(UserActivityType.ADMIN_USER_CHANGED, startedAt);
        awaitDelivered(UserActivityType.ADMIN_AUDIT_TOGGLED, startedAt);
        // строка изменения учётной записи называет её идентификатором: имя учётной записи журнал не хранит
        String accountId = jdbcTemplate.queryForObject("SELECT id FROM users WHERE username = ?", String.class, username);
        assertThat(deliveredSince(UserActivityType.ADMIN_USER_CHANGED, startedAt))
                .extracting(UserActivityEventEntity::getEntityId).contains(accountId);

        // и выход выполняется
        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
    }

    private String loginToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
                .andExpect(status().isOk()).andReturn();
        return com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(), "$.data.token");
    }

    private long sessions() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM sessions", Long.class);
    }

    /** Писатель уже отвергнут хранилищем: события ждут повтора. */
    private void awaitDeliveryFailing() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (!writer.deliveryFailing()) {
            if (System.nanoTime() >= deadline) {
                fail("the writer did not attempt the queued events");
            }
            Thread.sleep(20);
        }
    }

    private void awaitDelivered(UserActivityType type, Instant startedAt) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (!deliveredSince(type, startedAt).isEmpty()) {
                return;
            }
            Thread.sleep(50);
        }
        fail("no " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s");
    }

    /** События теста: контекст общий, в журнале остаются строки предыдущих тестов. */
    private List<UserActivityEventEntity> deliveredSince(UserActivityType type, Instant startedAt) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500).stream()
                .filter(event -> !event.getOccurredAt().isBefore(startedAt))
                .toList();
    }
}
