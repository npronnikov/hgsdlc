package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UserActivitySettingsCacheTest {

    /** Загрузчик, которому известны значения конфигурации: копия строится из них до первого чтения базы. */
    private final UserActivitySettingsResolver resolver = configuredResolver();
    /** Фоновые обновления, которые планировщик держит, пока тест их не запустит. */
    private final List<Runnable> background = new ArrayList<>();
    private Runnable reconciliation;
    private final UserActivitySettingsCache cache = new UserActivitySettingsCache(resolver, holdingExecutor());

    /** До первого запроса настройки читаются одним запросом; дальше читатели видят только память. */
    @Test
    void startLoadsTheSettingsOnceAndReadersAreServedFromMemory() {
        when(resolver.current()).thenReturn(settings(false, 730));

        // пока база не прочитана, действуют значения конфигурации
        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isTrue();
        cache.start();

        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isFalse();
        assertThat(cache.retentionDays(ActivityCategory.ASSISTANT)).isEqualTo(730);
        verify(resolver, times(1)).current();
        clearInvocations(resolver);
        for (int request = 0; request < 50; request++) {
            cache.isEnabled(ActivityCategory.AUTH);
            cache.retentionDays(ActivityCategory.USER_MUTATION);
        }
        verifyNoInteractions(resolver);
    }

    /** Первое чтение не удалось: остаются значения конфигурации, чтение повторяется в фоне, пока не выйдет. */
    @Test
    void unreadableFirstLoadKeepsConfiguredValuesAndRetriesInBackground() {
        when(resolver.current()).thenThrow(new IllegalStateException("database unavailable"))
                .thenReturn(settings(false, 730));

        cache.start();
        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isTrue();

        runBackground();

        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isFalse();
    }

    /** Отказ после успешной загрузки не стирает прочитанное: действует последняя копия. */
    @Test
    void failureAfterTheFirstLoadKeepsTheLastLoadedSettings() {
        when(resolver.current()).thenReturn(settings(false, 730)).thenThrow(new IllegalStateException("database unavailable"));
        cache.start();

        cache.requestRefresh();
        runBackground();

        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isFalse();
        assertThat(cache.retentionDays(ActivityCategory.ASSISTANT)).isEqualTo(730);
    }

    /** Изменение пришло во время чтения: прочитанное могло устареть — следом читается снова. */
    @Test
    void changeArrivingDuringALoadIsFollowedByAnotherLoad() {
        AtomicInteger reads = new AtomicInteger();
        when(resolver.current()).thenAnswer(invocation -> {
            boolean first = reads.incrementAndGet() == 1;
            // первое чтение застало категорию включённой — и тут же пришло уведомление об изменении
            if (first) {
                cache.requestRefresh();
            }
            return settings(first, 365);
        });

        cache.start();
        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isTrue();

        runBackground();

        assertThat(reads).hasValue(2);
        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isFalse();
    }

    /** Серия уведомлений — одно фоновое чтение; нить уведомления базу не читает. */
    @Test
    void manyNotificationsShareOneBackgroundLoad() {
        when(resolver.current()).thenReturn(settings(false, 730));
        cache.start();
        clearInvocations(resolver);

        for (int notification = 0; notification < 10; notification++) {
            cache.requestRefresh();
        }
        verifyNoInteractions(resolver);

        runBackground();
        runBackground();

        verify(resolver, times(1)).current();
    }

    /** Правка напрямую в базе без уведомления замечается сверкой. */
    @Test
    void reconciliationReloadsWithoutAnyNotification() {
        when(resolver.current()).thenReturn(settings(true, 365), settings(false, 730));
        cache.start();
        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isTrue();

        reconciliation.run();
        runBackground();

        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isFalse();
    }

    /** Изменение закоммичено в этой нити: действует до её возвращения, без фоновой очереди. */
    @Test
    void committedChangeAppliesBeforeTheThreadReturns() {
        when(resolver.current()).thenReturn(settings(true, 365), settings(false, 730));
        cache.start();
        assertThat(background).isEmpty();

        cache.onSettingsChanged(new UserActivitySettingsChangedEvent());

        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isFalse();
        assertThat(background).isEmpty();
    }

    private static UserActivitySettingsResolver configuredResolver() {
        UserActivitySettingsResolver resolver = mock(UserActivitySettingsResolver.class);
        when(resolver.configured()).thenReturn(settings(true, 365));
        return resolver;
    }

    /** Планировщик, который держит задачи до явного запуска: сверку — отдельно, обновления — очередью. */
    private ScheduledExecutorService holdingExecutor() {
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        when(executor.schedule(any(Runnable.class), anyLong(), any())).thenAnswer(invocation -> {
            background.add(invocation.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        when(executor.scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any())).thenAnswer(invocation -> {
            reconciliation = invocation.getArgument(0);
            return mock(ScheduledFuture.class);
        });
        return executor;
    }

    private void runBackground() {
        List<Runnable> pending = new ArrayList<>(background);
        background.clear();
        pending.forEach(Runnable::run);
    }

    private static Map<ActivityCategory, CategorySettings> settings(boolean enabled, int retentionDays) {
        Map<ActivityCategory, CategorySettings> settings = new EnumMap<>(ActivityCategory.class);
        for (ActivityCategory category : ActivityCategory.values()) {
            settings.put(category, new CategorySettings(category, enabled, retentionDays, false, false, true,
                    retentionDays, true));
        }
        return settings;
    }
}
