package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Вход при недоступном хранилище журнала: без записи в журнал входа нет, но пользователь
 * получает объяснение, а не внутреннюю ошибку.
 */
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

    private long sessions() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM sessions", Long.class);
    }
}
