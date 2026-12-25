package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UserActivitySettingsCacheTest {

    private final UserActivitySettingsResolver resolver = mock(UserActivitySettingsResolver.class);
    private final UserActivitySettingsCache cache = new UserActivitySettingsCache(resolver);

    /**
     * Сброс пришёл, пока кэш читал базу (коммит переключения во время чтения): прочитанное до сброса
     * значение в кэше не остаётся — иначе выключенная категория записывалась бы ещё целый срок.
     */
    @Test
    void valueReadAcrossAChangeIsNotKept() {
        AtomicInteger enabled = new AtomicInteger(1);
        AtomicInteger reads = new AtomicInteger();
        when(resolver.all()).thenAnswer(invocation -> {
            reads.incrementAndGet();
            // первое чтение застало старое значение — и тут же коммит переключения сбросил кэш
            int current = enabled.get();
            if (reads.get() == 1) {
                enabled.set(0);
                cache.onSettingsChanged(new UserActivitySettingsChangedEvent());
            }
            return settings(current == 1);
        });

        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isFalse();
        assertThat(reads.get()).isEqualTo(2);
        // дальше значение берётся из кэша
        cache.isEnabled(ActivityCategory.ASSISTANT);
        assertThat(reads.get()).isEqualTo(2);
    }

    @Test
    void changeDropsTheCacheAndUnchangedReadsAreServedFromIt() {
        List<CategorySettings> enabled = settings(true);
        List<CategorySettings> disabled = settings(false);
        when(resolver.all()).thenReturn(enabled, disabled);

        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isTrue();
        assertThat(cache.isEnabled(ActivityCategory.AUTH)).isTrue();
        cache.onSettingsChanged(new UserActivitySettingsChangedEvent());

        assertThat(cache.isEnabled(ActivityCategory.ASSISTANT)).isFalse();
        verifyReads(2);
    }

    private void verifyReads(int expected) {
        org.mockito.Mockito.verify(resolver, org.mockito.Mockito.times(expected)).all();
    }

    private static List<CategorySettings> settings(boolean enabled) {
        return java.util.Arrays.stream(ActivityCategory.values()).map(category -> {
            CategorySettings settings = mock(CategorySettings.class);
            when(settings.category()).thenReturn(category);
            when(settings.enabled()).thenReturn(enabled);
            return settings;
        }).toList();
    }
}
