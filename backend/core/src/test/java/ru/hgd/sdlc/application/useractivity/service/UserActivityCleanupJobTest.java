package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.PurgedRows;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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

    private final UserActivityRepository repository = mock(UserActivityRepository.class);
    private final UserActivitySettingsCache settings = mock(UserActivitySettingsCache.class);
    private final UserActivityCleanupJob job = new UserActivityCleanupJob(repository, settings, mock(ClockPort.class));

    @Test
    void deletesInChunksUntilCategoryIsEmpty() {
        stubRetention(ActivityCategory.AUTH, 365);
        stubRetention(ActivityCategory.USER_MUTATION, 90);
        List<UUID> firstChunk = chunk(5000);
        List<UUID> lastChunk = chunk(10);
        when(repository.findExpiredIds(eq(List.of(UserActivityType.LOGIN, UserActivityType.LOGIN_FAILED,
                        UserActivityType.LOGOUT, UserActivityType.SESSION_EXPIRED, UserActivityType.ACCESS_DENIED)),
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
                UserActivityType.LOGOUT, UserActivityType.SESSION_EXPIRED, UserActivityType.ACCESS_DENIED)),
                eq(NOW.minusSeconds(10L * 24 * 3600)), anyInt());
        verify(repository).findExpiredIds(eq(List.of(UserActivityType.SECRET_VIEW)), eq(NOW.minusSeconds(20L * 24 * 3600)), anyInt());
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
                .when(repository).findExpiredIds(eq(List.of(UserActivityType.RUN_EVENT, UserActivityType.GATE_EVENT,
                        UserActivityType.AGENT_EVENT, UserActivityType.PUBLICATION_EVENT,
                        UserActivityType.INTEGRATION_CALL, UserActivityType.AUDIT_DELIVERY_FAILED,
                        UserActivityType.COMPONENT_UNAVAILABLE)), any(), anyInt());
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
        // границы периода сообщает само удаление: без архива строки порции отдельно не читаются
        verify(repository, never()).findAllById(any());
    }

    // событие об удалении пишется в той же транзакции, что и удаление: удалённых строк без события не остаётся
    @Test
    void purgeEventIsWrittenInTheDeletionTransaction() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(2);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        TransactionStatus status = mock(TransactionStatus.class);
        when(transactions.getTransaction(any())).thenReturn(status);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        stubDeletion();

        assertThat(withTransactions(null, recorder, transactions).cleanup(NOW)).isEqualTo(2);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(transactions, repository, recorder);
        order.verify(transactions).getTransaction(any());
        order.verify(repository).deleteByIdIn(ids);
        order.verify(recorder).record(any());
        order.verify(transactions).commit(status);
        verify(transactions, never()).rollback(any());
    }

    // хранилище не приняло событие об удалении: удаление откатывается, строки ждут следующего прохода
    @Test
    void rejectedPurgeEventRollsTheDeletionBack() {
        stubEveryCategory(90);
        List<UUID> ids = chunk(2);
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        org.mockito.Mockito.doThrow(new JournalUnavailableException()).when(recorder).record(any());
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        TransactionStatus status = mock(TransactionStatus.class);
        when(transactions.getTransaction(any())).thenReturn(status);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(ids, List.of());
        stubDeletion();

        assertThat(withTransactions(null, recorder, transactions).cleanup(NOW)).isZero();

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(transactions, repository);
        order.verify(repository).deleteByIdIn(ids);
        order.verify(transactions).rollback(status);
        verify(transactions, never()).commit(any());
    }

    @Test
    void retentionNeverGoesBelowTheConfiguredFloor() {
        stubRetention(ActivityCategory.AUTH, 10);
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setMinRetentionDays(180);
        when(repository.findExpiredIds(any(), any(), anyInt())).thenReturn(List.of());

        job(null, null, properties).cleanup(NOW);

        verify(repository).findExpiredIds(eq(List.of(UserActivityType.LOGIN, UserActivityType.LOGIN_FAILED,
                UserActivityType.LOGOUT, UserActivityType.SESSION_EXPIRED, UserActivityType.ACCESS_DENIED)),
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
        return new UserActivityCleanupJob(repository, settings, mock(ClockPort.class), properties, archive, recorder);
    }

    /** Сборка с транзакциями: удаление и событие об удалении идут в одной. */
    private UserActivityCleanupJob withTransactions(UserActivityArchivePort archive, UserActivityRecorder recorder,
                                                     PlatformTransactionManager transactions) {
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
        when(settings.retentionDays(category)).thenReturn(days);
        when(settings.get(category)).thenReturn(new CategorySettings(category, true, days, false, false, true, days, true));
    }

    private static List<UUID> chunk(int size) {
        List<UUID> ids = new ArrayList<>();
        IntStream.range(0, size).forEach(index -> ids.add(UUID.randomUUID()));
        return ids;
    }
}
