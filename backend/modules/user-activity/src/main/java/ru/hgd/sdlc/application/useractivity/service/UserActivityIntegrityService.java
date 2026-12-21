package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport.Problem;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityIntegrityPort;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Проверка целостности журнала: сверяет цепочку строк с их содержимым. Плановая проверка пишет
 * о найденном нарушении событие журнала о самом себе — с номерами строк, где цепочка разошлась, —
 * и строку ошибки в журнал приложения. Одно нарушение обнаруживается каждой проверкой заново,
 * пока строку не восстановят: у события нет состояния «уже известно». Прошедшая проверка оставляет
 * в журнале приложения строку с концом цепочки и подписью головы — якорь вне базы: по нему видно,
 * что журнал стал короче, даже когда в самой базе всё сходится.
 * <p>
 * Без хранилища с цепочкой (площадка пишет в топик) проверка отвечает «неприменимо» и ничего не пишет.
 * <p>
 * Плановую проверку за раз ведёт один экземпляр: он берёт аренду в базе на время проверки;
 * экземпляр, не получивший аренду, пропускает её без записи — нарушение обнаружит держатель.
 */
@Service
public class UserActivityIntegrityService {

    private static final Logger log = LoggerFactory.getLogger(UserActivityIntegrityService.class);
    private static final String SYSTEM_ACTOR = "system";
    private static final String JOURNAL = "user_activity";

    /** null — хранилища с цепочкой в контексте нет. */
    private final UserActivityIntegrityPort chain;
    private final UserActivityRecorder recorder;
    private final ClockPort clock;
    /** null — аренды в контексте нет (ручная сборка): проверка не согласуется между экземплярами. */
    private final UserActivityJobLease lease;
    private final Duration leaseDuration;

    @Autowired
    public UserActivityIntegrityService(ObjectProvider<UserActivityIntegrityPort> chain,
                                        UserActivityRecorder recorder,
                                        ClockPort clock,
                                        ObjectProvider<UserActivityJobLease> lease,
                                        AuditUserActivityProperties properties) {
        this(chain.getIfAvailable(), recorder, clock, lease.getIfAvailable(),
                Duration.ofSeconds(Math.max(1, properties.getJobLeaseSeconds())));
    }

    public UserActivityIntegrityService(UserActivityIntegrityPort chain, UserActivityRecorder recorder, ClockPort clock) {
        this(chain, recorder, clock, null, Duration.ofSeconds(1));
    }

    UserActivityIntegrityService(UserActivityIntegrityPort chain, UserActivityRecorder recorder, ClockPort clock,
                                 UserActivityJobLease lease, Duration leaseDuration) {
        this.chain = chain;
        this.recorder = recorder;
        this.clock = clock;
        this.lease = lease;
        this.leaseDuration = leaseDuration;
    }

    /** Отчёт о цепочке на текущий момент; исключение означает, что хранилище недоступно. */
    public UserActivityIntegrityReport verify() {
        return chain == null ? UserActivityIntegrityReport.notApplicable(clock.now()) : chain.verify();
    }

    /** Отчёт для ответа клиенту: журнал не читается — отказ с понятным кодом, а не внутренняя ошибка. */
    public UserActivityIntegrityReport readReport() {
        try {
            return verify();
        } catch (RuntimeException unreadable) {
            // одна строка без стектрейса: отказ повторяется на каждом чтении, пока хранилище не вернётся
            log.warn("user_activity_journal_unreadable operation=integrity error={}", unreadable.getMessage());
            throw new JournalUnavailableException(JournalUnavailableException.READ_MESSAGE, unreadable);
        }
    }

    /** Вызывается планировщиком системных задач; расписание — SystemJobs.USER_ACTIVITY_INTEGRITY_CHECK. */
    public void check() {
        if (lease != null && !lease.acquire(UserActivityJobLease.INTEGRITY, leaseDuration)) {
            // аренду держит другой экземпляр — он и проверяет; в журнале приложения видно, что проверка была
            log.info("user_activity_integrity_check_skipped reason=lease_held_by_another_instance");
            return;
        }
        try {
            checkLeased();
        } finally {
            if (lease != null) {
                lease.release(UserActivityJobLease.INTEGRITY);
            }
        }
    }

    private void checkLeased() {
        UserActivityIntegrityReport report = verify();
        if (!report.applicable()) {
            return;
        }
        // след успешной проверки: конец цепочки и подпись головы — якорь вне базы
        log.info("user_activity_integrity_{} verified_rows={} from_seq={} until_seq={} removed_rows={} algorithm={} head={}",
                report.intact() ? "ok" : "failed", report.verifiedRows(), report.fromSeq(), report.untilSeq(),
                report.removedRows(), report.algorithm(), report.headHash());
        if (!report.intact()) {
            log.error("user_activity_integrity_failed problems={} kinds={} seqs={}",
                    report.problemCount(), report.kinds(), report.seqs());
            record(report);
        }
    }

    private void record(UserActivityIntegrityReport report) {
        Problem first = report.problems().isEmpty() ? null : report.problems().get(0);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("problems", report.problemCount());
        details.put("kinds", report.kinds());
        details.put("seqs", report.seqs());
        details.put("verified_rows", report.verifiedRows());
        details.put("from_seq", report.fromSeq());
        details.put("until_seq", report.untilSeq());
        details.put("algorithm", report.algorithm());
        Map<String, Object> firstProblem = new LinkedHashMap<>();
        if (first != null) {
            firstProblem.put("seq", first.seq());
            firstProblem.put("kind", first.kind());
            firstProblem.put("detail", first.detail());
        }
        details.put("first", firstProblem);
        recorder.record(UserActivityRecord.builder()
                .type(UserActivityType.JOURNAL_INTEGRITY_FAILED)
                .action("journal.integrity_failed")
                .userId(SYSTEM_ACTOR)
                .displayName(SYSTEM_ACTOR)
                .onBehalfOf(SYSTEM_ACTOR)
                .entityType(JOURNAL)
                .entityId(JOURNAL)
                .result(ActivityResult.FAILURE)
                .errorCode(first == null ? "journal_integrity_failed" : first.kind())
                .errorMessage(first == null ? "Activity journal integrity check failed"
                        : "Activity journal integrity check failed: " + first.kind() + " at seq " + first.seq()
                        + " (" + report.problemCount() + " problems)")
                .details(details)
                .build());
    }
}
