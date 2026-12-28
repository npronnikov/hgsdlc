package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import java.util.Optional;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityStoreTransactions;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.PurgedRows;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.DeleteRefused;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class UserActivityCleanupJobTest {

    private static final Instant NOW = Instant.parse("2026-11-23T03:17:00Z");
    private static final Instant OLDEST = Instant.parse("2026-10-01T10:00:00Z");
    private static final Instant NEWEST = Instant.parse("2026-10-02T10:00:00Z");
    private static final String AUTH_RETENTION = UserActivitySettingsResolver.retentionKey(ActivityCategory.AUTH);
    private static final long DAY = 24 * 3600;

    private final UserActivityRepository repository = mock(UserActivityRepository.class);
    private final UserActivitySettingsCache settings = mock(UserActivitySettingsCache.class);
    /** Сроки хранения по категориям, как их вернёт база перед запуском очистки. */
    private final Map<ActivityCategory, Integer> retention = new EnumMap<>(ActivityCategory.class);
    private final UserActivityCleanupJob job = new UserActivityCleanupJob(repository, settings, mock(ClockPort.class));

    @Test
    void deletesInChunksUntilCategoryIsEmpty() {
        stubRetention(ActivityCategory.AUTH, 365);
        stubRetention(ActivityCategory.USER_MUTATION, 90);
        List<UUID> firstChunk = chunk(5000);
        List<UUID> lastChunk = chunk(10);
        when(repository.findExpiredIds(eq(List.of(UserActivityType.LOGIN, UserActivityType.LOGIN_FAILED,
                        UserActivityType.LOGOUT, UserActivityType.ACCESS_DENIED)),
                eq(NOW.minusSeconds(365L * 24 * 3600)), anyInt()))
                .thenReturn(firstChunk, lastChunk, List.of());
        when(repository.findExpiredIds(eq(List.of(UserActivityType.USER_MUTATION)), any(), anyInt()))
                .thenReturn(List.of());
        stubDeletion();

        int deleted = job.cleanup(NOW);

        assertThat(deleted).isEqualTo(5010);
        verify(repository, times(2)).deleteByIdIn(org.mockito.ArgumentMatchers.argThat(ids -> !ids.isEmpty()));
        verify(repository).deleteByIdIn(lastChunk);
    }

    // очистку за раз ведёт один экземпляр: не получивший аренду пропускает запуск ничего не трогая
    @Test
    void cleanupIsSkippedWhileAnotherInstanceHoldsTheLease() {
        UserActivityJobLease lease = mock(UserActivityJobLease.class);
        when(lease.acquire(eq(UserActivityJobLease.CLEANUP), any())).thenReturn(false);
        stubRetention(ActivityCategory.AUTH, 365);

        int deleted = new UserActivityCleanupJob(repository, settings, mock(ClockPort.class), new AuditUserActivityProperties(),
                null, null, lease, null).cleanup(NOW);

        assertThat(deleted).isZero();
        verify(repository, never()).findExpiredIds(any(), any(), anyInt());
        verify(lease, never()).release(any());
    }

    @Test
    void cleanupRenewsTheLeaseBeforeEveryChunkAndReleasesItAtTheEnd() {
        UserActivityJobLease lease = mock(UserActivityJobLease.class);
        when(lease.acquire(eq(UserActivityJobLease.CLEANUP), any())).thenReturn(true);
        when(lease.renew(eq(UserActivityJobLease.CLEANUP), any())).thenReturn(true);
        stubRetention(ActivityCategory.AUTH, 365);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(List.of());

        new UserActivityCleanupJob(repository, settings, mock(ClockPort.class), new AuditUserActivityProperties(),
                null, null, lease, null).cleanup(NOW);

        verify(lease).release(UserActivityJobLease.CLEANUP);
    }

    // потерявший аренду посреди работы останавливается: удаление продолжает новый держатель
    @Test
    void cleanupStopsWhenTheLeaseIsLost() {
        UserActivityJobLease lease = mock(UserActivityJobLease.class);
        when(lease.acquire(eq(UserActivityJobLease.CLEANUP), any())).thenReturn(true);
        when(lease.renew(eq(UserActivityJobLease.CLEANUP), any())).thenReturn(false);
        stubRetention(ActivityCategory.AUTH, 365);

        int deleted = new UserActivityCleanupJob(repository, settings, mock(ClockPort.class), new AuditUserActivityProperties(),
                null, null, lease, null).cleanup(NOW);

        assertThat(deleted).isZero();
        verify(repository, never()).findExpiredIds(any(), any(), anyInt());
        verify(lease).release(UserActivityJobLease.CLEANUP);
    }

    @Test
    void retentionIsTakenPerCategoryNotFromOneSharedValue() {
        for (ActivityCategory category : ActivityCategory.values()) {
            stubRetention(category, category == ActivityCategory.AUTH ? 10 : 20);
        }
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(List.of());

        job(null, null, loosePolicy()).cleanup(NOW);

        verify(repository).findExpiredIds(eq(List.of(UserActivityType.LOGIN, UserActivityType.LOGIN_FAILED,
                UserActivityType.LOGOUT, UserActivityType.ACCESS_DENIED)),
                eq(NOW.minusSeconds(10L * 24 * 3600)), anyInt());
        verify(repository).findExpiredIds(eq(List.of(UserActivityType.USER_MUTATION)), eq(NOW.minusSeconds(20L * 24 * 3600)), anyInt());
    }

    @Test
    void failureInOneCategoryDoesNotStopTheOthers() {
        for (ActivityCategory category : ActivityCategory.values()) {
            stubRetention(category, 90);
        }
        // все типы падают, кроме системных: категория идёт в перечислении последней.
        // Общий бросающий стаб — через doThrow: when(...) на уже бросающем моке сам бы бросил.
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
                .when(repository).findExpiredIds(any(), any(), anyInt());
        org.mockito.Mockito.doReturn(chunk(3))
                .when(repository).findExpiredIds(eq(List.of(UserActivityType.AUDIT_DELIVERY_FAILED)),
                        any(), anyInt());
        stubDeletion();

        int deleted = job.cleanup(NOW);

        assertThat(deleted).isEqualTo(3);
    }

    @Test
    void nothingToDeleteMeansNoDeletes() {
        for (ActivityCategory category : ActivityCategory.values()) {
            stubRetention(category, 90);
        }
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(List.of());

        assertThat(job.cleanup(NOW)).isZero();
        verify(repository, never()).deleteByIdIn(any());
    }

    @Test
    void archivedRowsAreCopiedBeforeDeletionAndBothStepsAreJournaled() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(3);
        List<UserActivityEventEntity> rows = List.of(event(), event(), event());
        UserActivityArchivePort archive = mock(UserActivityArchivePort.class);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        when(repository.findAllById(ids)).thenReturn(rows);
        when(archive.archive(rows)).thenReturn(new UserActivityArchivePort.ArchiveResult("batch-1", "abc123", 42, 3));
        stubDeletion();

        int deleted = job(archive, recorder, new AuditUserActivityProperties()).cleanup(NOW);

        assertThat(deleted).isEqualTo(ids.size());
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(archive, repository);
        order.verify(archive).archive(rows);
        order.verify(repository).deleteByIdIn(ids);
        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).record(events.capture());
        UserActivityRecord archived = events.getAllValues().get(0);
        UserActivityRecord purged = events.getAllValues().get(1);
        assertThat(archived.getType()).isEqualTo(UserActivityType.JOURNAL_ARCHIVED);
        assertThat(archived.getUserId()).isEqualTo("system");
        assertThat(archived.getDetails()).containsEntry("batch_id", "batch-1").containsEntry("checksum", "abc123")
                .containsEntry("rows", 3).containsEntry("category", "auth").containsKey("oldest").containsKey("newest");
        assertThat(purged.getType()).isEqualTo(UserActivityType.JOURNAL_PURGED);
        assertThat(purged.getDetails()).containsEntry("reason", "retention").containsEntry("rows", 3);
    }

    // событие очистки само говорит, есть ли копия удалённых строк и в каком пакете, — по отсутствию
    // соседнего события архивации это не доказать
    @Test
    void purgedEventNamesTheArchiveCopyAndTheBatch() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(2);
        UserActivityArchivePort archive = mock(UserActivityArchivePort.class);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        when(repository.findAllById(ids)).thenReturn(List.of(event(), event()));
        when(archive.archive(any())).thenReturn(new UserActivityArchivePort.ArchiveResult("batch-1", "0".repeat(64), 42, 2));
        stubDeletion();

        job(archive, recorder, new AuditUserActivityProperties()).cleanup(NOW);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).record(events.capture());
        UserActivityRecord archived = events.getAllValues().get(0);
        assertThat(archived.getDetails()).containsEntry("checksum", "0".repeat(64)).containsEntry("bytes", 42L);
        UserActivityRecord purged = events.getAllValues().get(1);
        assertThat(purged.getDetails()).containsEntry("archive", "file").containsEntry("batch_id", "batch-1");
    }

    @Test
    void jobEventsAreWrittenOnBehalfOfTheScheduleAgainstTheJournalItself() {
        stubEveryCategory(90);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(chunk(2), List.of());
        stubDeletion();
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);

        job(null, recorder, new AuditUserActivityProperties()).cleanup(NOW);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(events.capture());
        // задачу запускает только планировщик, а объект её работы — сам журнал, как у остальных событий о журнале
        assertThat(events.getValue().isScheduled()).isTrue();
        assertThat(events.getValue().getEntityType()).isEqualTo("user_activity");
        assertThat(events.getValue().getEntityId()).isEqualTo("user_activity");
        assertThat(events.getValue().getDetails()).containsEntry("trigger", "schedule");
    }

    // в prod очистка без архивной копии не выполняется: истёкшие строки остаются, в журнал приложения — предупреждение
    @Test
    void prodWithoutAnArchiveKeepsExpiredRowsAndWarns(CapturedOutput output) {
        stubEveryCategory(90);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(chunk(2));
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);

        int deleted = job(null, recorder, new AuditUserActivityProperties(), true).cleanup(NOW);

        assertThat(deleted).isZero();
        verify(repository, never()).deleteByIdIn(any());
        // отказ — не удаление: события очистки нет
        verify(recorder, never()).record(any());
        assertThat(output).contains("user_activity_purge_blocked").contains("reason=no_archive").contains("profile=prod");
    }

    // вне prod удаление без копии разрешено по умолчанию — как прежде
    @Test
    void nonProdWithoutAnArchivePurgesByDefault() {
        stubEveryCategory(90);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(chunk(2), List.of());
        stubDeletion();

        assertThat(job(null, null, new AuditUserActivityProperties(), false).cleanup(NOW)).isEqualTo(2);
        verify(repository).deleteByIdIn(any());
    }

    // оператор явно разрешил удаление без копии: в prod очистка идёт, событие называет отсутствие копии
    @Test
    void prodWithoutAnArchivePurgesWhenExplicitlyAllowed() {
        stubEveryCategory(90);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(chunk(2), List.of());
        stubDeletion();
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setPurgeWithoutArchive(true);

        assertThat(job(null, recorder, properties, true).cleanup(NOW)).isEqualTo(2);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(events.capture());
        assertThat(events.getValue().getDetails()).containsEntry("archive", "none").doesNotContainKey("batch_id");
    }

    // явный запрет действует и вне prod
    @Test
    void nonProdWithoutAnArchiveKeepsRowsWhenExplicitlyForbidden(CapturedOutput output) {
        stubEveryCategory(90);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(chunk(2));
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setPurgeWithoutArchive(false);

        assertThat(job(null, null, properties, false).cleanup(NOW)).isZero();

        verify(repository, never()).deleteByIdIn(any());
        assertThat(output).contains("user_activity_purge_blocked").contains("profile=non-prod");
    }

    // в prod архив задан, но не принимает запись: это не копия — очистка заблокирована, как без архива,
    // и в журнале приложения названа причина
    @Test
    void prodWithAnArchiveThatCannotWriteKeepsTheRows(CapturedOutput output) {
        stubEveryCategory(90);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(chunk(2));
        UserActivityArchivePort broken = mock(UserActivityArchivePort.class);
        when(broken.unavailabilityReason()).thenReturn(Optional.of("not_writable"));

        assertThat(job(broken, null, new AuditUserActivityProperties(), true).cleanup(NOW)).isZero();

        verify(repository, never()).deleteByIdIn(any());
        verify(broken, never()).archive(any());
        assertThat(output).contains("user_activity_purge_blocked").contains("reason=archive_unavailable");
    }

    // то же при переполнении: строки не удаляются без копии, причина названа
    @Test
    void prodOverflowWithAnArchiveThatCannotWriteKeepsTheRows(CapturedOutput output) {
        stubEveryCategory(90);
        when(repository.countAll()).thenReturn(1_000_000L);
        when(repository.findOldestIds(any(), anyInt())).thenReturn(chunk(2));
        UserActivityArchivePort broken = mock(UserActivityArchivePort.class);
        when(broken.unavailabilityReason()).thenReturn(Optional.of("not_writable"));
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setStorageMaxRows(1_000);

        assertThat(job(broken, null, properties, true).cleanup(NOW)).isZero();

        verify(repository, never()).deleteByIdIn(any());
        assertThat(output).contains("user_activity_storage_overflow_blocked").contains("reason=archive_unavailable");
    }

    // сломанный архив не вечная блокировка: явное разрешение удалять без копии действует и здесь
    @Test
    void prodWithABrokenArchivePurgesWhenExplicitlyAllowed() {
        stubEveryCategory(90);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(chunk(2), List.of());
        stubDeletion();
        UserActivityArchivePort broken = mock(UserActivityArchivePort.class);
        when(broken.unavailabilityReason()).thenReturn(Optional.of("not_writable"));
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setPurgeWithoutArchive(true);

        assertThat(job(broken, null, properties, true).cleanup(NOW)).isEqualTo(2);

        verify(repository).deleteByIdIn(any());
    }

    // в prod заданный архив снимает запрет: копия записана, строки удалены
    @Test
    void prodWithAnArchivePurges() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(2);
        UserActivityArchivePort archive = mock(UserActivityArchivePort.class);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        when(repository.findAllById(ids)).thenReturn(List.of(event(), event()));
        when(archive.archive(any())).thenReturn(new UserActivityArchivePort.ArchiveResult("batch-1", "abc123", 42, 2));
        stubDeletion();

        assertThat(job(archive, null, new AuditUserActivityProperties(), true).cleanup(NOW)).isEqualTo(2);

        verify(repository).deleteByIdIn(ids);
    }

    // будет ли у порции копия, решает purge() одним вопросом архиву: очистка по сроку спрашивает
    // один раз на непустую порцию — две порции, два вопроса
    @Test
    void archiveIsAskedOncePerPortionOfTheRetentionPurge() {
        stubEveryCategory(90);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(chunk(5000), chunk(10), List.of());
        UserActivityArchivePort archive = workingArchive();
        stubDeletion();

        assertThat(job(archive, null, new AuditUserActivityProperties(), true).cleanup(NOW)).isEqualTo(5010);

        verify(repository, times(2)).deleteByIdIn(any());
        verify(archive, times(2)).unavailabilityReason();
        verify(archive, times(2)).archive(any());
        // сроки хранения читаются из базы один раз на запуск
        verify(settings, times(1)).current();
    }

    // то же для очистки по квоте: одна порция — один вопрос архиву
    @Test
    void archiveIsAskedOncePerPortionOfTheOverflowPurge() {
        stubEveryCategory(3650);
        AuditUserActivityProperties properties = loosePolicy();
        properties.setStorageMaxRows(1_000);
        when(repository.countAll()).thenReturn(960L);
        when(repository.findOldestIds(any(), anyInt())).thenReturn(chunk(160));
        UserActivityArchivePort archive = workingArchive();
        stubDeletion();

        assertThat(job(archive, null, properties, true).cleanup(NOW)).isEqualTo(160);

        verify(repository, times(1)).deleteByIdIn(any());
        verify(archive, times(1)).unavailabilityReason();
    }

    // архив ответил «готов» на единственный вопрос и «не пишется» следом: решение уже принято,
    // доступный архив обязан принять пакет — копия записана, событие очистки называет её.
    // Прежняя вторая проверка опускала копию, и строки уходили без неё там, где она обязательна
    @Test
    void archiveThatStopsAnsweringAfterTheCheckStillGetsTheCopy(CapturedOutput output) {
        stubEveryCategory(90);
        List<UUID> ids = chunk(2);
        List<UserActivityEventEntity> rows = List.of(event(), event());
        UserActivityArchivePort flapping = mock(UserActivityArchivePort.class);
        when(flapping.unavailabilityReason()).thenReturn(Optional.empty(), Optional.of("not_writable"));
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        when(repository.findAllById(ids)).thenReturn(rows);
        when(flapping.archive(rows)).thenReturn(new UserActivityArchivePort.ArchiveResult("batch-1", "abc123", 42, 2));
        stubDeletion();
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);

        assertThat(job(flapping, recorder, new AuditUserActivityProperties(), true).cleanup(NOW)).isEqualTo(2);

        verify(flapping, times(1)).unavailabilityReason();
        verify(flapping).archive(rows);
        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).record(events.capture());
        assertThat(events.getAllValues()).extracting(UserActivityRecord::getType)
                .containsExactly(UserActivityType.JOURNAL_ARCHIVED, UserActivityType.JOURNAL_PURGED);
        assertThat(events.getAllValues().get(1).getDetails())
                .containsEntry("archive", "file").containsEntry("batch_id", "batch-1");
        assertThat(output).doesNotContain("user_activity_purge_blocked");
    }

    // экземпляр не узнал об увеличении срока хранения: в его кеше ещё 365 дней, в базе уже 730.
    // Очистка читает срок из базы перед запуском — записи возрастом 400 дней остаются
    @Test
    void cleanupFollowsTheRetentionStoredInTheDatabaseNotTheCachedOne() {
        AuditUserActivityProperties properties = loosePolicy();
        SystemSettingStore store = mock(SystemSettingStore.class);
        when(store.findSetting(anyString())).thenAnswer(invocation -> Optional.ofNullable(
                stored(invocation.getArgument(0), "365")));
        when(store.findSettings(anyList())).thenAnswer(invocation -> {
            List<SystemSetting> rows = new ArrayList<>();
            for (Object key : (Collection<?>) invocation.getArgument(0)) {
                SystemSetting row = stored((String) key, "730");
                if (row != null) {
                    rows.add(row);
                }
            }
            return rows;
        });
        UserActivitySettingsCache cache = new UserActivitySettingsCache(new UserActivitySettingsResolver(properties, store));
        // кеш наполнен прежним сроком, и срок его жизни не истёк
        assertThat(cache.retentionDays(ActivityCategory.AUTH)).isEqualTo(365);

        new UserActivityCleanupJob(repository, cache, mock(ClockPort.class), properties, null, null).cleanup(NOW);

        List<UserActivityType> auth = List.of(UserActivityType.LOGIN, UserActivityType.LOGIN_FAILED,
                UserActivityType.LOGOUT, UserActivityType.ACCESS_DENIED);
        verify(repository).findExpiredIds(eq(auth), eq(NOW.minusSeconds(730 * DAY)), anyInt());
        verify(repository, never()).findExpiredIds(eq(auth), eq(NOW.minusSeconds(365 * DAY)), anyInt());
    }

    // сроки хранения не прочитаны — запуск пропускается целиком: по устаревшему сроку строки
    // ушли бы раньше времени; аренда при этом возвращается
    @Test
    void cleanupIsSkippedWhenTheRetentionPolicyCannotBeRead(CapturedOutput output) {
        when(settings.current()).thenThrow(new IllegalStateException("settings store is down"));
        UserActivityJobLease lease = mock(UserActivityJobLease.class);
        when(lease.acquire(eq(UserActivityJobLease.CLEANUP), any())).thenReturn(true);

        int deleted = new UserActivityCleanupJob(repository, settings, mock(ClockPort.class),
                new AuditUserActivityProperties(), null, null, lease, null).cleanup(NOW);

        assertThat(deleted).isZero();
        verify(repository, never()).findExpiredIds(any(), any(), anyInt());
        verify(repository, never()).countAll();
        verify(lease).release(UserActivityJobLease.CLEANUP);
        assertThat(output).contains("user_activity_cleanup_skipped reason=settings_unreadable");
    }

    // переполнение без архива в prod не удаляет старейшие строки: как и переполнение, упёршееся в срок хранения
    @Test
    void prodWithoutAnArchiveBlocksTheOverflowPurgeAndWarns(CapturedOutput output) {
        stubEveryCategory(3650);
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setStorageMaxRows(1_000);
        when(repository.countAll()).thenReturn(960L);
        when(repository.findOldestIds(any(), anyInt())).thenReturn(chunk(160));

        assertThat(job(null, null, properties, true).cleanup(NOW)).isZero();

        verify(repository, never()).deleteByIdIn(any());
        assertThat(output).contains("user_activity_storage_overflow_blocked").contains("reason=no_archive");
    }

    @Test
    void archiveFailureKeepsTheRowsInTheJournal() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(3);
        UserActivityArchivePort archive = mock(UserActivityArchivePort.class);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids);
        when(repository.findAllById(ids)).thenReturn(List.of(event()));
        when(archive.archive(any())).thenThrow(new IllegalStateException("archive disk full"));

        assertThat(job(archive, recorder, new AuditUserActivityProperties()).cleanup(NOW)).isZero();

        verify(repository, never()).deleteByIdIn(any());
        verify(recorder, never()).record(any());
    }

    /** Не удавшееся удаление не оставляет события «заархивировано»: строки остались в журнале. */
    @Test
    void archivedEventIsNotWrittenWhenTheDeletionFails() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(3);
        UserActivityArchivePort archive = mock(UserActivityArchivePort.class);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids);
        when(repository.findAllById(ids)).thenReturn(List.of(event()));
        when(archive.archive(any())).thenReturn(new UserActivityArchivePort.ArchiveResult("batch-1", "abc123", 42, 3));
        org.mockito.Mockito.doThrow(new IllegalStateException("delete rejected")).when(repository).deleteByIdIn(ids);

        assertThat(job(archive, recorder, new AuditUserActivityProperties()).cleanup(NOW)).isZero();

        verify(recorder, never()).record(any());
    }

    /**
     * База отказала удалять роли приложения: одно предупреждение на запуск с кодом роли очистки — остальные
     * категории и квота не пробуются, событие об удалении не пишется, ошибка не плодится по категориям.
     */
    @Test
    void refusedDeletionWithoutThePurgeRoleWarnsOncePerRun(CapturedOutput output) {
        stubEveryCategory(90);
        List<UUID> ids = chunk(2);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids);
        when(repository.deleteByIdIn(ids)).thenThrow(new DeleteRefused("permission denied", null));

        assertThat(job(null, null, new AuditUserActivityProperties()).cleanup(NOW)).isZero();

        assertThat(output).contains("user_activity_purge_refused reason=purge_without_maintenance_role")
                .doesNotContain("user_activity_cleanup_failed");
        verify(repository, times(1)).findExpiredIds(any(), any(), anyInt());
    }

    /** Под ролью очистки отказ — не отсутствие роли, а неисправность прав: обычная ошибка, очистка идёт дальше. */
    @Test
    void refusedDeletionUnderThePurgeRoleIsAnOrdinaryFailure(CapturedOutput output) {
        stubEveryCategory(90);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(chunk(2));
        org.mockito.Mockito.doThrow(new DeleteRefused("permission denied", null)).when(repository).deleteByIdIn(any());
        UserActivityStoreTransactions purgeRole = new UserActivityStoreTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }

            @Override
            public boolean purgesWithMaintenanceRole() {
                return true;
            }
        };

        assertThat(withTransactions(null, null, purgeRole).cleanup(NOW)).isZero();

        assertThat(output).contains("user_activity_cleanup_failed").doesNotContain("purge_without_maintenance_role");
        verify(repository, times(ActivityCategory.values().length)).findExpiredIds(any(), any(), anyInt());
    }

    @Test
    void withoutArchiveRowsAreDeletedAndThePurgeIsStillJournaled() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(2);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        stubDeletion();

        assertThat(job(null, recorder, new AuditUserActivityProperties()).cleanup(NOW)).isEqualTo(ids.size());

        verify(repository, never()).findAllById(any());
        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(events.capture());
        assertThat(events.getAllValues()).extracting(UserActivityRecord::getType).containsOnly(UserActivityType.JOURNAL_PURGED);
    }

    // без архива событие очистки всё равно говорит, сколько строк и за какой период удалено
    @Test
    void withoutArchiveThePurgeEventNamesTheDeletedRowsAndTheirPeriod() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(2);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        stubDeletion();

        job(null, recorder, new AuditUserActivityProperties()).cleanup(NOW);

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(events.capture());
        assertThat(events.getValue().getDetails()).containsEntry("rows", 2)
                .containsEntry("oldest", OLDEST.toString()).containsEntry("newest", NEWEST.toString())
                .containsEntry("reason", "retention");
        // копии удалённых строк нет — и событие об очистке говорит это прямо
        assertThat(events.getValue().getDetails()).containsEntry("archive", "none").doesNotContainKey("batch_id");
        // границы периода сообщает само удаление: без архива строки порции отдельно не читаются
        verify(repository, never()).findAllById(any());
    }

    // событие об удалении ставится в очередь внутри транзакции удаления, а пишется после её коммита —
    // отдельной транзакцией писателя, как и все события журнала
    @Test
    @SuppressWarnings("unchecked")
    void deletionAndItsEventsAreOneUnitOfWorkOfTheStoreTransaction() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(2);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        UserActivityStoreTransactions transactions = mock(UserActivityStoreTransactions.class);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        stubDeletion();

        UserActivityCleanupJob job = withTransactions(null, recorder, transactions);

        assertThat(job.cleanup(NOW)).isZero();
        // вне транзакции хранилища не удаляется и не записывается ничего
        verify(repository, never()).deleteByIdIn(any());
        verify(recorder, never()).record(any());

        // работа выполняется внутри транзакции хранилища, а события о ней уходят рекордеру только после неё:
        // откат не оставляет записи об удалении, которого не было
        when(transactions.inTransaction(org.mockito.ArgumentMatchers.<Supplier<Integer>>any()))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        org.mockito.Mockito.clearInvocations(repository, transactions, recorder);
        assertThat(job.cleanup(NOW)).isEqualTo(2);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(repository, transactions, recorder);
        order.verify(transactions).inTransaction(org.mockito.ArgumentMatchers.<Supplier<Integer>>any());
        order.verify(repository).deleteByIdIn(ids);
        order.verify(recorder, times(1)).record(any());
    }

    @Test
    void retentionNeverGoesBelowTheConfiguredFloor() {
        stubRetention(ActivityCategory.AUTH, 10);
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMinRetentionDays(180);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(List.of());

        job(null, null, properties).cleanup(NOW);

        verify(repository).findExpiredIds(eq(List.of(UserActivityType.LOGIN, UserActivityType.LOGIN_FAILED,
                UserActivityType.LOGOUT, UserActivityType.ACCESS_DENIED)),
                eq(NOW.minusSeconds(180L * 24 * 3600)), anyInt());
    }

    @Test
    void overflowPurgesOldestRowsDownToTheWarningThreshold() {
        stubEveryCategory(3650);
        AuditUserActivityProperties properties = loosePolicy();
        properties.setStorageMaxRows(1_000);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        when(repository.countAll()).thenReturn(960L);
        List<UUID> oldest = chunk(160);
        when(repository.findOldestIds(eq(NOW), eq(160))).thenReturn(oldest);
        stubDeletion();

        int deleted = job(null, recorder, properties).cleanup(NOW);

        assertThat(deleted).isEqualTo(160);
        verify(repository).deleteByIdIn(oldest);
        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(events.capture());
        assertThat(events.getValue().getType()).isEqualTo(UserActivityType.JOURNAL_PURGED);
        assertThat(events.getValue().getDetails()).containsEntry("reason", "overflow").doesNotContainKey("category");
    }

    @Test
    void overflowKeepsRowsOfMandatoryCategoriesUntilTheirOwnRetentionExpires(
            CapturedOutput output) {
        stubEveryCategory(365);
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setStorageMaxRows(1_000);
        properties.setMandatoryCategories(List.of(ActivityCategory.AUTH));
        when(repository.countAll()).thenReturn(1_000L);
        when(repository.findOldestIds(any(), anyInt())).thenReturn(List.of());

        assertThat(job(null, null, properties).cleanup(NOW)).isZero();

        verify(repository).findOldestIds(eq(NOW.minusSeconds(365L * 24 * 3600)), eq(1000 - 800));
        verify(repository, never()).deleteByIdIn(any());
        // удалять нечего: журнал переполнен, а срок хранения делать это запрещает
        assertThat(output).contains("user_activity_storage_overflow_blocked");
    }

    @Test
    void defaultPolicyKeepsMandatoryRowsForAtLeastAYearUnderOverflow() {
        stubEveryCategory(30);
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setStorageMaxRows(1_000);
        when(repository.countAll()).thenReturn(1_000L);
        when(repository.findOldestIds(any(), anyInt())).thenReturn(List.of());

        assertThat(job(null, null, properties).cleanup(NOW)).isZero();

        // без настройки развёртывания граница — год: переполнение не удаляет строки моложе
        verify(repository).findOldestIds(eq(NOW.minusSeconds(365L * 24 * 3600)), eq(1_000 - 800));
        verify(repository, never()).deleteByIdIn(any());
    }

    // граница переполнения — минимальный срок хранения, а не срок необязательной категории: такие строки
    // могут быть удалены раньше своего срока, но моложе минимального срока переполнение не трогает
    @Test
    void overflowFloorIsTheMinimumRetentionEvenForAnOptionalCategoryWithALongerRetention() {
        stubEveryCategory(3650);
        AuditUserActivityProperties properties = loosePolicy();
        properties.setMinRetentionDays(30);
        properties.setStorageMaxRows(1_000);
        when(repository.countAll()).thenReturn(1_000L);
        when(repository.findOldestIds(any(), anyInt())).thenReturn(List.of());

        job(null, null, properties).cleanup(NOW);

        verify(repository).findOldestIds(eq(NOW.minusSeconds(30L * 24 * 3600)), eq(1_000 - 800));
        verify(repository, never()).deleteByIdIn(any());
    }

    @Test
    void overflowIsSkippedBelowTheForceThreshold() {
        stubEveryCategory(3650);
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setStorageMaxRows(1_000);
        when(repository.countAll()).thenReturn(949L);

        assertThat(job(null, null, properties).cleanup(NOW)).isZero();

        verify(repository, never()).findOldestIds(any(), anyInt());
    }

    /** Удаление отвечает тем, что удалило: строки порции и их период — их событие очистки и сообщает. */
    private void stubDeletion() {
        when(repository.deleteByIdIn(any())).thenAnswer(invocation -> new PurgedRows(
                ((Collection<UUID>) invocation.getArgument(0)).size(), OLDEST, NEWEST));
    }

    private UserActivityCleanupJob job(UserActivityArchivePort archive, UserActivityRecorder recorder,
                                       AuditUserActivityProperties properties) {
        return job(archive, recorder, properties, false);
    }

    /** Профиль задаёт умолчание удаления без архива: в prod оно запрещено. */
    private UserActivityCleanupJob job(UserActivityArchivePort archive, UserActivityRecorder recorder,
                                       AuditUserActivityProperties properties, boolean production) {
        return new UserActivityCleanupJob(repository, settings, mock(ClockPort.class), properties, archive, recorder,
                null, null, production);
    }

    /** Сборка с транзакциями: удаление и событие об удалении идут в одной. */
    private UserActivityCleanupJob withTransactions(UserActivityArchivePort archive, UserActivityRecorder recorder,
                                                     UserActivityStoreTransactions transactions) {
        return new UserActivityCleanupJob(repository, settings, mock(ClockPort.class), new AuditUserActivityProperties(),
                archive, recorder, null, transactions);
    }

    /** Пустая политика: срок и квота проверяются сами по себе, без обязательных категорий политики по умолчанию. */
    private static AuditUserActivityProperties loosePolicy() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMandatoryCategories(List.of());
        properties.setMinRetentionDays(0);
        return properties;
    }

    private void stubEveryCategory(int days) {
        for (ActivityCategory category : ActivityCategory.values()) {
            stubRetention(category, days);
        }
    }

    private static UserActivityEventEntity event() {
        return UserActivityEventEntity.builder().id(UUID.randomUUID()).userId("alice").usernameSnapshot("Alice")
                .eventType(UserActivityType.LOGIN).action("auth.login").occurredAt(Instant.parse("2026-11-01T10:00:00Z"))
                .result(ActivityResult.SUCCESS).build();
    }

    private void stubRetention(ActivityCategory category, int days) {
        retention.put(category, days);
        when(settings.current()).thenAnswer(invocation -> {
            Map<ActivityCategory, CategorySettings> policy = new EnumMap<>(ActivityCategory.class);
            // категория без заданного срока читается с нулевым сроком
            for (ActivityCategory each : ActivityCategory.values()) {
                policy.put(each, policy(each, retention.getOrDefault(each, 0)));
            }
            return policy;
        });
    }

    private static CategorySettings policy(ActivityCategory category, int days) {
        return new CategorySettings(category, true, days, false, false, true, days, true);
    }

    /** Исправный архив: готов писать и принимает любой пакет. */
    private static UserActivityArchivePort workingArchive() {
        UserActivityArchivePort archive = mock(UserActivityArchivePort.class);
        when(archive.unavailabilityReason()).thenReturn(Optional.empty());
        when(archive.archive(any())).thenReturn(new UserActivityArchivePort.ArchiveResult("batch-1", "abc123", 42, 2));
        return archive;
    }

    /** Строка таблицы настроек: срок хранения — заданным числом дней; остальных ключей в базе нет. */
    private static SystemSetting stored(String key, String authRetentionDays) {
        if (!key.endsWith(".retention_days")) {
            return null;
        }
        return SystemSetting.builder().settingKey(key)
                .settingValue(key.equals(AUTH_RETENTION) ? authRetentionDays : "365").build();
    }

    private static List<UUID> chunk(int size) {
        List<UUID> ids = new ArrayList<>();
        IntStream.range(0, size).forEach(index -> ids.add(UUID.randomUUID()));
        return ids;
    }
}
