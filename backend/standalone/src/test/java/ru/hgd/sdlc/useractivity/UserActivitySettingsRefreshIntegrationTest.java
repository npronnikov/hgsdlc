package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsCache;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Переключатель на настоящем конвейере, Standalone на H2: экземпляр один, уведомления кластера нет —
 * действует событие этого экземпляра после коммита.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserActivitySettingsRefreshIntegrationTest {

    private static final String ASSISTANT_ENABLED = "audit.user_activity.events.assistant.enabled";

    @Autowired
    private UserActivitySettingsService settings;
    @Autowired
    private UserActivitySettingsCache cache;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void committedChangeAppliesBeforeTheRequestReturnsAndRolledBackOneChangesNothing() {
        boolean before = cache.isEnabled(ActivityCategory.ASSISTANT);
        assertThat(stored(ASSISTANT_ENABLED)).isNull();

        // ROLLBACK: ни строки, ни события после коммита — копия как была
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            settings.update("assistant", !before, null, "admin");
            status.setRollbackOnly();
        });
        assertThat(stored(ASSISTANT_ENABLED)).isNull();
        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isEqualTo(before);

        // COMMIT: новое значение действует уже когда запрос вернулся, и страница настроек согласована с ним
        CategorySettings updated = settings.update("assistant", !before, null, "admin");
        assertThat(updated.enabled()).isEqualTo(!before);
        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isEqualTo(!before);
        List<CategorySettings> view = settings.view();
        assertThat(view).hasSize(ActivityCategory.values().length);
        assertThat(view.get(ActivityCategory.ASSISTANT.ordinal()).enabled()).isEqualTo(!before);
    }

    /** Копия — контекст общий с другими тестами: возвращают значения по умолчанию тем же путём, что и переключатель. */
    @AfterEach
    void restoreDefaults() {
        await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(6)).until(() -> writer.pendingCount() == 0);
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        cache.onSettingsChanged(new UserActivitySettingsChangedEvent());
    }

    private String stored(String key) {
        List<String> values = jdbcTemplate.queryForList("SELECT setting_value FROM system_settings WHERE setting_key = ?",
                String.class, key);
        return values.isEmpty() ? null : values.get(0);
    }
}
