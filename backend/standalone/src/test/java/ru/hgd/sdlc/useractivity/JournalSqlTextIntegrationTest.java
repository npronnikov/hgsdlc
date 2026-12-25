package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Неудачное чтение журнала не оставляет команды SQL: когда чтение падает на базе, Spring приводит
 * в сообщении исключения весь оператор — журнал хранит только стабильный код, без текста.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalSqlTextIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private UserActivityRepository repository;

    @SpyBean
    private UserActivityQueryService queryService;

    @AfterEach
    void journalReadsAgain() {
        reset(queryService);
    }

    @Test
    void journalReadThatFailsOnTheDatabaseLeavesACodeWithoutTheStatement() throws Exception {
        String body = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String admin = objectMapper.readTree(body).path("data").path("token").asText();
        awaitIdle();
        // чтение журнала падает настоящим запросом к отсутствующей таблице: исключение переводит сам Spring
        doAnswer(call -> {
            new JdbcTemplate(Objects.requireNonNull(jdbcTemplate.getDataSource())).queryForList(
                    "select uaee1_0_.id from user_activity_events_missing where uaee1_0_.action = 'x[1]'");
            return null;
        }).when(queryService).list(any(), any());

        mockMvc.perform(get("/api/user-activity").header("Authorization", "Bearer " + admin))
                .andExpect(status().is5xxServerError());

        awaitEvent(UserActivityType.JOURNAL_ACCESSED, "user_activity.list", 1);
        UserActivityEventEntity event = events(UserActivityType.JOURNAL_ACCESSED).get(0);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        // текст ошибки журнал не хранит: неудачу называет стабильный код
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getErrorCode()).isEqualTo("internal_error");
        // ни имени класса исключения, ни оператора — ни в коде, ни в сведениях
        assertThat(event.getErrorCode() + event.getDetailsJson()).doesNotContain("SQL grammar [")
                .doesNotContain("select uaee1_0_.id").doesNotContain("BadSqlGrammar")
                .doesNotContain("user_activity_events_missing");
    }

    private void awaitEvent(UserActivityType type, String action, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (events(type).stream().filter(event -> action.equals(event.getAction())).count() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(events(type)).extracting(UserActivityEventEntity::getAction).contains(action);
    }

    /** События, записанные после ответа, уже в таблице: очередь пуста ещё когда нить записи несёт последний батч. */
    private void awaitIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        for (int calm = 0; calm < 4 && System.nanoTime() < deadline; Thread.sleep(50)) {
            long pending = writer.pendingCount();
            calm = pending == 0 ? calm + 1 : 0;
        }
        assertThat(writer.pendingCount()).isZero();
    }

    private List<UserActivityEventEntity> events(UserActivityType type) {
        return repository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }
}
