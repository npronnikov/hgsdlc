package ru.hgd.sdlc.application.useractivity.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport.Problem;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityIntegrityPort;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.Map;
import java.util.List;

import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Плановая проверка цепочки: целая — оставляет след в журнале приложения, нарушенная — пишет об этом
 * в журнал и в журнал приложения.
 */
@ExtendWith(OutputCaptureExtension.class)
class UserActivityIntegrityServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-23T03:47:00Z");

    private final UserActivityIntegrityPort chain = mock(UserActivityIntegrityPort.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ClockPort clock = mock(ClockPort.class);
    private final UserActivityIntegrityService service = new UserActivityIntegrityService(chain, recorder, clock);

    // журнал не читается: ответ клиенту — отказ с кодом журнала одной строкой, плановая проверка — прежнее исключение
    @Test
    void unreadableJournalIsRejectedWithTheJournalCodeForTheClient(CapturedOutput output) {
        when(chain.verify()).thenThrow(new IllegalStateException("User activity chain cannot be read: table not found"));

        org.assertj.core.api.Assertions.assertThatThrownBy(service::readReport)
                .isInstanceOf(JournalUnavailableException.class)
                .hasMessage(JournalUnavailableException.READ_MESSAGE);
        org.assertj.core.api.Assertions.assertThatThrownBy(service::verify)
                .isInstanceOf(IllegalStateException.class);
        assertThat(output).contains("user_activity_journal_unreadable operation=integrity")
                .doesNotContain("IllegalStateException");
    }

    // плановую проверку за раз ведёт один экземпляр: не получивший аренду пропускает её, но оставляет след
    @Test
    void checkIsSkippedWhileAnotherInstanceHoldsTheLease(CapturedOutput output) {
        UserActivityJobLease lease = mock(UserActivityJobLease.class);
        UserActivityIntegrityService leased = new UserActivityIntegrityService(chain, recorder, clock, lease,
                Duration.ofSeconds(60));
        when(lease.acquire(UserActivityJobLease.INTEGRITY, Duration.ofSeconds(60))).thenReturn(false);

        leased.check();

        verify(chain, never()).verify();
        verify(recorder, never()).record(any());
        verify(lease, never()).release(any());
        // по журналу приложения отличимо «нарушений нет» от «проверка не работала»
        assertThat(output).contains("user_activity_integrity_check_skipped reason=lease_held_by_another_instance");
    }

    /** Успешная проверка оставляет в журнале приложения якорь вне базы: конец цепочки и подпись головы. */
    @Test
    void intactCheckLeavesTheChainEndAndTheHeadSignatureInTheApplicationLog(CapturedOutput output) {
        when(chain.verify()).thenReturn(new UserActivityIntegrityReport(true, "hmac_sha256", true, 90, 3L, 99L, 7, 2,
                0, List.of(), NOW, "Hab:" + "0".repeat(64)));

        service.check();

        verify(recorder, never()).record(any());
        assertThat(output).contains("user_activity_integrity_ok verified_rows=90 from_seq=3 until_seq=99")
                .contains("head=Hab:");
    }

    @Test
    void leaseIsReleasedAfterTheCheckEvenWhenTheChainIsBroken() {
        UserActivityJobLease lease = mock(UserActivityJobLease.class);
        UserActivityIntegrityService leased = new UserActivityIntegrityService(chain, recorder, clock, lease,
                Duration.ofSeconds(60));
        when(lease.acquire(UserActivityJobLease.INTEGRITY, Duration.ofSeconds(60))).thenReturn(true);
        when(chain.verify()).thenReturn(report(List.of(new Problem(12, "modified", "the row content does not match its hash"))));

        leased.check();

        verify(recorder).record(any());
        verify(lease).release(UserActivityJobLease.INTEGRITY);
    }

    @Test
    void intactChainLeavesNoTrace(CapturedOutput output) {
        when(chain.verify()).thenReturn(report(List.of()));

        service.check();

        verify(recorder, never()).record(any());
        assertThat(output).doesNotContain("user_activity_integrity_failed");
    }

    @Test
    void brokenChainIsJournalledWithTheNumbersOfTheBrokenRows(CapturedOutput output) {
        when(chain.verify()).thenReturn(report(List.of(new Problem(12, "modified", "the row content does not match its hash"),
                new Problem(48, "link", "does not follow seq 15"), new Problem(48, "marker", "…"))));

        service.check();

        ArgumentCaptor<UserActivityRecord> event = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(event.capture());
        assertThat(event.getValue().getType()).isEqualTo(UserActivityType.JOURNAL_INTEGRITY_FAILED);
        assertThat(event.getValue().getAction()).isEqualTo("journal.integrity_failed");
        assertThat(event.getValue().getUserId()).isEqualTo("system");
        assertThat(event.getValue().getOnBehalfOf()).isEqualTo("system");
        assertThat(event.getValue().getEntityType()).isEqualTo("user_activity");
        assertThat(event.getValue().getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getValue().getErrorCode()).isEqualTo("modified");
        assertThat(event.getValue().getErrorMessage()).contains("modified at seq 12").contains("3 problems");
        assertThat(event.getValue().getDetails())
                .containsEntry("problems", 3L)
                .containsEntry("kinds", List.of("modified", "link", "marker"))
                .containsEntry("seqs", List.of(12L, 48L, 48L))
                .containsEntry("verified_rows", 90L)
                .containsEntry("from_seq", 3L)
                .containsEntry("until_seq", 99L)
                .containsEntry("algorithm", "hmac_sha256");
        assertThat(firstProblem(event.getValue())).containsEntry("seq", 12L).containsEntry("kind", "modified");
        // нарушение видно и в журнале приложения, с номерами строк
        assertThat(output).contains("ERROR").contains("user_activity_integrity_failed problems=3")
                .contains("seqs=[12, 48, 48]").contains("kinds=[modified, link, marker]");
        assertThat(output).contains("user_activity_integrity_failed verified_rows=90 from_seq=3 until_seq=99");
    }

    @Test
    void everyCheckReportsTheViolationAgainUntilTheRowIsRestored() {
        when(chain.verify()).thenReturn(report(List.of(new Problem(12, "modified", "…"))));

        service.check();
        service.check();

        // у события нет состояния «уже известно»: иначе одно выключение проверки скрывало бы нарушение
        verify(recorder, org.mockito.Mockito.times(2)).record(any());
    }

    @Test
    void withoutAChainNothingIsVerifiedOrWritten() {
        when(clock.now()).thenReturn(NOW);
        UserActivityIntegrityService withoutChain =
                new UserActivityIntegrityService((UserActivityIntegrityPort) null, recorder, clock);

        UserActivityIntegrityReport report = withoutChain.verify();
        withoutChain.check();

        assertThat(report.applicable()).isFalse();
        assertThat(report.intact()).isTrue();
        assertThat(report.checkedAt()).isEqualTo(NOW);
        verify(recorder, never()).record(any());
    }

    @Test
    void unavailableStoreIsNotMistakenForABrokenChain() {
        when(chain.verify()).thenThrow(new IllegalStateException("store is down"));
        Logger logger = (Logger) LoggerFactory.getLogger(UserActivityIntegrityService.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.check())
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
        // хранилище не ответило — нарушения не найдено, и писать всё равно некуда
        verify(recorder, never()).record(any());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstProblem(UserActivityRecord event) {
        return (Map<String, Object>) event.getDetails().get("first");
    }

    private static UserActivityIntegrityReport report(List<Problem> problems) {
        return new UserActivityIntegrityReport(true, "hmac_sha256", problems.isEmpty(), 90, 3L, 99L, 7, 2,
                problems.size(), problems, NOW);
    }
}
