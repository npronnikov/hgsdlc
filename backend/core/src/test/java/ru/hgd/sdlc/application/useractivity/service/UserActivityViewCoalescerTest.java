package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityViewCoalescerTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T10:00:00Z"));
    private final UserActivityViewCoalescer coalescer = new UserActivityViewCoalescer(60, clock);

    @Test
    void firstViewIsWrittenAndRepeatsInsideTheWindowAreMerged() {
        assertThat(coalescer.offer("alice|projects.get|project|null")).isEqualTo(1);

        clock.advance(Duration.ofSeconds(59));
        assertThat(coalescer.offer("alice|projects.get|project|null")).isZero();
        clock.advance(Duration.ofMillis(500));
        assertThat(coalescer.offer("alice|projects.get|project|null")).isZero();
    }

    @Test
    void firstViewAfterTheWindowReportsHowManyItStandsFor() {
        coalescer.offer("k");
        coalescer.offer("k");
        coalescer.offer("k");

        clock.advance(Duration.ofSeconds(60));

        // окно считается от начала, а не от последнего просмотра: событие стоит за два слитых просмотра и себя
        assertThat(coalescer.offer("k")).isEqualTo(3);
        assertThat(coalescer.offer("k")).isZero();
    }

    @Test
    void viewOfADisabledCategoryOpensNoWindow() {
        UserActivitySettingsCache settings = Mockito.mock(UserActivitySettingsCache.class);
        Mockito.when(settings.isEnabled(ActivityCategory.USER_VIEW)).thenReturn(false);
        org.springframework.test.util.ReflectionTestUtils.setField(coalescer, "settings", settings);

        assertThat(coalescer.offer("alice|projects.get|project|1")).isZero();

        // окна от незаписанного просмотра не осталось: первое открытие после включения записано
        Mockito.when(settings.isEnabled(ActivityCategory.USER_VIEW)).thenReturn(true);
        assertThat(coalescer.offer("alice|projects.get|project|1")).isEqualTo(1);
    }

    @Test
    void otherUsersResourcesAndActionsAreNotMerged() {
        assertThat(coalescer.offer("alice|projects.get|project|1")).isEqualTo(1);
        assertThat(coalescer.offer("bob|projects.get|project|1")).isEqualTo(1);
        assertThat(coalescer.offer("alice|projects.get|project|2")).isEqualTo(1);
        assertThat(coalescer.offer("alice|runs.get|run|1")).isEqualTo(1);
    }

    @Test
    void windowIsAtLeastOneSecond() {
        UserActivityViewCoalescer immediate = new UserActivityViewCoalescer(0, clock);

        assertThat(immediate.offer("k")).isEqualTo(1);
        assertThat(immediate.offer("k")).isZero();
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    // пользователь дозагрузил тот же список внутри окна: показано больше записей — отдельное событие
    @Test
    void aGrownListOfTheSameResourceIsJournaledAgain() {
        assertThat(coalescer.offer("alice|projects.get|project|projects", 50)).isEqualTo(1);
        assertThat(coalescer.offer("alice|projects.get|project|projects", 50)).isZero();
        assertThat(coalescer.offer("alice|projects.get|project|projects", 50)).isZero();

        assertThat(coalescer.offer("alice|projects.get|project|projects", 100)).isEqualTo(1);
        assertThat(coalescer.offer("alice|projects.get|project|projects", 100)).isZero();
        assertThat(coalescer.offer("alice|projects.get|project|projects", 150)).isEqualTo(1);
    }

    // обновление страницы, вернувшее столько же или меньше, — повтор, а не новая порция
    @Test
    void sameOrSmallerNumberOfShownRecordsStaysMerged() {
        assertThat(coalescer.offer("alice|projects.get|project|projects", 50)).isEqualTo(1);

        assertThat(coalescer.offer("alice|projects.get|project|projects", 50)).isZero();
        assertThat(coalescer.offer("alice|projects.get|project|projects", 30)).isZero();
    }

    // у опрашиваемых журналов и детальных запросов число показанного не известно: сливаются, как прежде
    @Test
    void viewWithoutAKnownNumberOfRecordsIsMergedAsBefore() {
        assertThat(coalescer.offer("alice|runs.audit|run|r1", null)).isEqualTo(1);

        assertThat(coalescer.offer("alice|runs.audit|run|r1", null)).isZero();
        assertThat(coalescer.offer("alice|runs.audit|run|r1", null)).isZero();
    }
}
