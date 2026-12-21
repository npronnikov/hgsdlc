package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Недоступное хранилище журнала: операция, которая пишется в журнал в одной транзакции с собой,
 * не выполняется, но пользователь получает объяснение, а не внутреннюю ошибку.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginWithUnavailableJournalIntegrationTest {

    private static final String LOGIN_BODY = "{\"username\":\"admin\",\"password\":\"admin\"}";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @SpyBean
    private JdbcUserActivityStore store;

    @Test
    void loginIsRejectedWithAnExplanationWhenTheJournalDoesNotAcceptTheLoginEvent() throws Exception {
        long sessionsBefore = sessions();
        doThrow(new DataAccessResourceFailureException("journal store is down"))
                .when(store).appendInCallerTransaction(any());

        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("audit_journal_unavailable"))
                // объяснение есть, а текст ошибки хранилища остаётся в журнале приложения
                .andExpect(jsonPath("$.error.message").value(notNullValue()))
                .andExpect(jsonPath("$.error.message").value(not(containsString("journal store is down"))));

        // входа не было: сессия не создана
        assertThat(sessions()).isEqualTo(sessionsBefore);

        // хранилище снова принимает события — вход восстанавливается и записывается
        reset(store);
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
                .andExpect(status().isOk());
        assertThat(sessions()).isEqualTo(sessionsBefore + 1);
    }

    // тот же понятный отказ — у каждой операции, которая пишется в журнал в одной транзакции с собой
    @Test
    void operationsJournaledInTheSameTransactionAreRejectedWithTheExplanationToo() throws Exception {
        String token = loginToken();
        doThrow(new DataAccessResourceFailureException("journal store is down"))
                .when(store).appendInCallerTransaction(any());

        String username = "ua." + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"password123\","
                                + "\"display_name\":\"Outage\",\"global_role\":\"ADMIN\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("audit_journal_unavailable"));
        mockMvc.perform(patch("/api/settings/user-activity/assistant").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("audit_journal_unavailable"));
        // операции не выполнены
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM users WHERE username = ?", Long.class, username)).isZero();

        // хранилище снова принимает события — выход выполняется
        reset(store);
        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
    }

    private String loginToken() throws Exception {
        String body = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.data.token");
    }

    private long sessions() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM sessions", Long.class);
    }
}
