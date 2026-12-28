package ru.hgd.sdlc.application.useractivity.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryStateMarkerTest {

    @TempDir
    Path tempDir;

    @Test
    void blankDirectoryDisablesTheMarkerAndNothingIsReported() {
        DeliveryStateMarker marker = DeliveryStateMarker.open("  ", "node");

        assertThat(marker.enabled()).isFalse();
        assertThat(marker.begin().kind()).isEqualTo(DeliveryStateMarker.Kind.CLEAN);
        marker.pending(3, Instant.EPOCH, true);
        marker.cleanStop();
    }

    @Test
    void missingDirectoryIsCreatedAndAnUnwritableOneDisablesTheMarkerWithoutFailing() throws IOException {
        Path created = tempDir.resolve("nested/state");
        DeliveryStateMarker marker = DeliveryStateMarker.open(created.toString(), "node");
        assertThat(marker.enabled()).isTrue();
        marker.begin();
        assertThat(Files.list(created)).hasSize(1);

        // вместо каталога — файл: создать каталог нельзя, журнал продолжает работать без метки
        Path file = tempDir.resolve("not-a-directory");
        Files.writeString(file, "occupied");
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        Logger logger = (Logger) LoggerFactory.getLogger(DeliveryStateMarker.class);
        logger.addAppender(lines);
        try {
            DeliveryStateMarker disabled = DeliveryStateMarker.open(file.toString(), "node");
            assertThat(disabled.enabled()).isFalse();
            assertThat(disabled.begin().kind()).isEqualTo(DeliveryStateMarker.Kind.CLEAN);
            assertThat(lines.list).extracting(ILoggingEvent::getFormattedMessage)
                    .anySatisfy(message -> assertThat(message).startsWith("user_activity_state_marker_disabled"));
        } finally {
            logger.detachAppender(lines);
            lines.stop();
        }
    }

    @Test
    void firstStartFindsNoMarkerAndASecondStartWithoutACleanStopReportsAnUncleanOne() {
        String dir = tempDir.resolve("state").toString();

        DeliveryStateMarker first = DeliveryStateMarker.open(dir, "node-1");
        assertThat(first.begin().kind()).isEqualTo(DeliveryStateMarker.Kind.CLEAN);
        // процесс не остановился: cleanStop не вызван
        assertThat(Files.exists(tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1")))).isTrue();

        DeliveryStateMarker.PreviousStop previous = DeliveryStateMarker.open(dir, "node-1").begin();

        assertThat(previous.kind()).isEqualTo(DeliveryStateMarker.Kind.UNCLEAN);
        assertThat(previous.startedAt()).isNotNull();
        assertThat(previous.updatedAt()).isNotNull();
        assertThat(previous.lastKnownPending()).isZero();
        assertThat(previous.firstFailureAt()).isNull();
        assertThat(previous.reports()).isEmpty();
    }

    @Test
    void cleanStopRemovesTheMarkerOfItsOwnNodeOnly() {
        String dir = tempDir.resolve("state").toString();
        DeliveryStateMarker mine = DeliveryStateMarker.open(dir, "node-1");
        mine.begin();
        DeliveryStateMarker other = DeliveryStateMarker.open(dir, "node-2");
        other.begin();

        mine.cleanStop();

        assertThat(Files.exists(tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1")))).isFalse();
        assertThat(Files.exists(tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-2")))).isTrue();
    }

    @Test
    void markerKeepsTheWaitingCountAndTheStartOfTheOutageAndClearsThemOnRecovery() {
        String dir = tempDir.resolve("state").toString();
        DeliveryStateMarker marker = DeliveryStateMarker.open(dir, "node-1");
        marker.begin();
        Instant firstFailureAt = Instant.parse("2026-12-21T23:00:00Z");

        marker.pending(12, firstFailureAt, true);
        assertThat(read(dir, "node-1")).contains("pending=12").contains("first_failure_at=2026-12-21T23\\:00\\:00Z");

        // между записями меньше секунды: счётчик обновляется не чаще раза в секунду
        marker.pending(13, firstFailureAt, false);
        assertThat(read(dir, "node-1")).contains("pending=12");
        marker.pending(14, firstFailureAt, true);
        assertThat(read(dir, "node-1")).contains("pending=14");

        marker.pending(0, null, true);
        assertThat(read(dir, "node-1")).contains("pending=0").doesNotContain("first_failure_at");
    }

    /**
     * Недоставленный итог живёт в метке, пока хранилище не примет его событие: счётчик ждущих событий
     * при этом продолжает обновляться, корректная остановка оставляет итог с отметкой, а после
     * записи события метка снимается.
     */
    @Test
    void undeliveredReportKeepsTheMarkerAndIsReadBackByTheNextStart() throws Exception {
        String dir = tempDir.resolve("state").toString();
        DeliveryStateMarker stopping = DeliveryStateMarker.open(dir, "node-1");
        stopping.begin();
        UserActivityWriter.DeliveryReport report = report(new UUID(0, 1), "run-1");

        stopping.reportUndelivered(report);
        // работающий запуск: метка без отметки остановки, итог в ней, счётчик ждущих не заморожен
        assertThat(markerProperty(dir, "node-1", "reports")).contains("\"reason\":\"shutdown\"");
        assertThat(read(dir, "node-1")).doesNotContain("stop=");
        stopping.pending(12, Instant.parse("2026-12-21T23:00:00Z"), true);
        assertThat(read(dir, "node-1")).contains("pending=12");
        assertThat(markerProperty(dir, "node-1", "reports")).contains("\"reason\":\"shutdown\"");

        stopping.cleanStop();
        // метка осталась: остановка была корректной, но итог не дошёл до журнала
        DeliveryStateMarker next = DeliveryStateMarker.open(dir, "node-1");
        DeliveryStateMarker.PreviousStop previous = next.begin();
        assertThat(previous.kind()).isEqualTo(DeliveryStateMarker.Kind.REPORT_PENDING);
        assertThat(previous.reports()).containsExactly(report);
        // новый запуск переписал метку без отметки остановки, но итог в ней остался: журнал его ещё не принял
        assertThat(read(dir, "node-1")).doesNotContain("stop=");
        assertThat(markerProperty(dir, "node-1", "reports")).contains("\"reason\":\"shutdown\"");
        next.cleanStop();
        Path marker = tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1"));
        assertThat(Files.exists(marker)).isTrue();
        assertThat(Files.readString(marker)).contains("stop=report_pending");
        assertThat(markerProperty(dir, "node-1", "reports")).contains("\"reason\":\"shutdown\"");
        // и пережил бы ещё одну аварию: снова прочитан как недоставленный итог
        assertThat(DeliveryStateMarker.open(dir, "node-1").begin().kind())
                .isEqualTo(DeliveryStateMarker.Kind.REPORT_PENDING);
        // журнал записал итог — теперь корректная остановка снимает метку
        DeliveryStateMarker delivered = DeliveryStateMarker.open(dir, "node-1");
        delivered.begin();
        delivered.reportDelivered(report.eventId());
        delivered.cleanStop();
        assertThat(Files.exists(marker)).isFalse();
    }

    /** Переносящий итог запуск погиб: итог читается и вместе со свидетельством некорректной остановки. */
    @Test
    void reportOfAKilledRunIsReadTogetherWithTheUncleanStop() throws Exception {
        String dir = tempDir.resolve("state").toString();
        UserActivityWriter.DeliveryReport first = report(new UUID(0, 2), "run-2");
        UserActivityWriter.DeliveryReport second = report(new UUID(0, 3), "run-3");
        DeliveryStateMarker open = DeliveryStateMarker.open(dir, "node-1");
        open.begin();
        open.reportUndelivered(first);
        open.reportUndelivered(second);
        open.pending(7, Instant.parse("2026-12-21T23:00:00Z"), true);
        // процесса «нет»: cleanStop не вызван

        DeliveryStateMarker.PreviousStop previous = DeliveryStateMarker.open(dir, "node-1").begin();

        assertThat(previous.kind()).isEqualTo(DeliveryStateMarker.Kind.UNCLEAN);
        assertThat(previous.lastKnownPending()).isEqualTo(7);
        assertThat(previous.reports()).containsExactly(first, second);
        assertThat(previous.firstFailureAt()).isEqualTo(Instant.parse("2026-12-21T23:00:00Z"));
    }

    /** Тот же итог не хранится дважды, а другой ждущий итог добавляется рядом. */
    @Test
    void sameReportIsStoredOnceAndAnotherWaitingReportIsAdded() throws Exception {
        String dir = tempDir.resolve("state").toString();
        DeliveryStateMarker marker = DeliveryStateMarker.open(dir, "node-1");
        marker.begin();
        UserActivityWriter.DeliveryReport report = report(new UUID(0, 4), "run-4");
        marker.reportUndelivered(report);
        marker.reportUndelivered(report);
        assertThat(DeliveryStateMarker.open(dir, "node-1").begin().reports()).containsExactly(report);

        DeliveryStateMarker again = DeliveryStateMarker.open(dir, "node-1");
        again.begin();
        again.reportUndelivered(report(new UUID(0, 5), "run-5"));
        again.cleanStop();
        assertThat(DeliveryStateMarker.open(dir, "node-1").begin().reports())
                .containsExactly(report, report(new UUID(0, 5), "run-5"));
    }

    /** Потеря, итог которой сохранить не удалось, не даёт снять метку: следующий запуск узнает о ней как о некорректной остановке. */
    @Test
    void lossWithoutASavedReportKeepsTheMarkerAsWitness() throws Exception {
        String dir = tempDir.resolve("state").toString();
        DeliveryStateMarker marker = DeliveryStateMarker.open(dir, "node-1");
        marker.begin();
        marker.reportUndelivered(null);
        marker.pending(4, Instant.EPOCH, true);

        marker.cleanStop();

        Path file = tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1"));
        assertThat(Files.exists(file)).isTrue();
        assertThat(Files.readString(file)).contains("pending=4").doesNotContain("stop=");
        assertThat(DeliveryStateMarker.open(dir, "node-1").begin().kind()).isEqualTo(DeliveryStateMarker.Kind.UNCLEAN);
    }

    /** Метка прежнего выпуска хранила один итог свойством {@code report}: он тоже читается. */
    @Test
    void markerOfThePreviousReleaseWithASingleReportIsRead() throws Exception {
        String dir = tempDir.resolve("state").toString();
        DeliveryStateMarker marker = DeliveryStateMarker.open(dir, "node-1");
        marker.begin();
        UserActivityWriter.DeliveryReport report = report(new UUID(0, 6), "run-6");
        marker.reportUndelivered(report);
        marker.cleanStop();
        Properties current = new Properties();
        try (var input = Files.newInputStream(tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1")))) {
            current.load(input);
        }
        String single = current.getProperty("reports");
        single = single.substring(1, single.length() - 1);
        Files.writeString(tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1")),
                "node=node-1\nstop=report_pending\nreport=" + single + "\n");

        DeliveryStateMarker.PreviousStop previous = DeliveryStateMarker.open(dir, "node-1").begin();

        assertThat(previous.kind()).isEqualTo(DeliveryStateMarker.Kind.REPORT_PENDING);
        assertThat(previous.reports()).containsExactly(report);
    }

    /** Метка хранит ограниченное число ждущих итогов: старейший назван счётом по типам и уступает место. */
    @Test
    void oldestWaitingReportsAreDroppedWhenTheMarkerIsFull() throws Exception {
        String dir = tempDir.resolve("state").toString();
        DeliveryStateMarker marker = DeliveryStateMarker.open(dir, "node-1");
        marker.begin();
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        Logger logger = (Logger) LoggerFactory.getLogger(DeliveryStateMarker.class);
        logger.addAppender(lines);
        try {
            for (int i = 0; i < 21; i++) {
                marker.reportUndelivered(report(new UUID(0, 100 + i), "run-" + i));
            }
            // счёт и типы — в журнале приложения; поимённо потерянных знает итог в метке
            assertThat(lines.list).extracting(ILoggingEvent::getFormattedMessage)
                    .anySatisfy(message -> assertThat(message).startsWith("user_activity_delivery_report_dropped")
                            .contains("lost_events=2").contains("lost_by_type={USER_MUTATION=2}"));
            assertThat(lines.list).extracting(ILoggingEvent::getFormattedMessage)
                    .allSatisfy(message -> assertThat(message)
                            .doesNotContain("run-0").doesNotContain("alice").doesNotContain("lost="));
        } finally {
            logger.detachAppender(lines);
            lines.stop();
        }
        marker.cleanStop();

        List<UserActivityWriter.DeliveryReport> kept = DeliveryStateMarker.open(dir, "node-1").begin().reports();
        assertThat(kept).hasSize(20);
        assertThat(kept.get(0).lost().get(0).entityId()).isEqualTo("run-1");
        assertThat(kept.get(19).lost().get(0).entityId()).isEqualTo("run-20");
    }

    /** Номер процесса мог достаться другой программе: живой процесс с другим моментом запуска — не хозяин метки. */
    @Test
    void reusedPidOfADeadPredecessorIsNotMistakenForARunningOwner() throws Exception {
        String dir = tempDir.resolve("state").toString();
        Path marker = tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1"));
        Files.createDirectories(marker.getParent());
        Process stranger = new ProcessBuilder("sleep", "30").start();
        try {
            String stale = "node=node-1\npid=" + stranger.pid() + "\nprocess_started_at=2020-01-01T00:00:00Z\n"
                    + "started_at=2026-12-21T22:00:00Z\nupdated_at=2026-12-21T23:00:00Z\npending=4\n";
            Files.writeString(marker, stale);

            DeliveryStateMarker.PreviousStop previous = DeliveryStateMarker.open(dir, "node-1").begin();

            assertThat(previous.kind()).isEqualTo(DeliveryStateMarker.Kind.UNCLEAN);
            assertThat(previous.lastKnownPending()).isEqualTo(4);
        } finally {
            stranger.destroyForcibly();
        }
    }

    /** Свой номер процесса (перезапуск в контейнере с тем же pid) с другим моментом запуска — своя устаревшая метка. */
    @Test
    void ownPidWithAnotherStartInstantIsReadAsOwnStaleMarker() throws Exception {
        String dir = tempDir.resolve("state").toString();
        Path marker = tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1"));
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, "node=node-1\npid=" + ProcessHandle.current().pid() + "\nprocess_started_at=2020-01-01T00:00:00Z\n"
                + "started_at=2026-12-21T22:00:00Z\nupdated_at=2026-12-21T23:00:00Z\npending=2\n");

        DeliveryStateMarker.PreviousStop previous = DeliveryStateMarker.open(dir, "node-1").begin();

        assertThat(previous.kind()).isEqualTo(DeliveryStateMarker.Kind.UNCLEAN);
        assertThat(previous.lastKnownPending()).isEqualTo(2);
    }

    /** Живой хозяин метки с тем же номером процесса и тем же моментом запуска: метка не читается и не трогается. */
    @Test
    void liveOwnerWithTheSamePidAndStartInstantKeepsItsMarker() throws Exception {
        String dir = tempDir.resolve("state").toString();
        Path marker = tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1"));
        Files.createDirectories(marker.getParent());
        Process owner = new ProcessBuilder("sleep", "30").start();
        try {
            // момент запуска хозяина — тем же способом, каким его узнаёт метка
            Optional<Instant> started = ProcessHandle.of(owner.pid()).flatMap(handle -> handle.info().startInstant());
            assertThat(started).isPresent();
            String foreign = "node=node-1\npid=" + owner.pid() + "\nprocess_started_at=" + started.get() + "\n"
                    + "started_at=2026-12-21T22:00:00Z\nupdated_at=2026-12-21T23:00:00Z\npending=4\n";
            Files.writeString(marker, foreign);
            DeliveryStateMarker sharing = DeliveryStateMarker.open(dir, "node-1");

            assertThat(sharing.begin().kind()).isEqualTo(DeliveryStateMarker.Kind.CLEAN);
            sharing.pending(9, Instant.EPOCH, true);
            sharing.cleanStop();

            assertThat(Files.readString(marker)).isEqualTo(foreign);
        } finally {
            owner.destroyForcibly();
        }
    }

    /** Метка прежнего выпуска без момента запуска, а номер процесса занят живым процессом: без метки, файл не трогаем. */
    @Test
    void livePidWithoutAStartInstantIsTreatedAsAForeignOwner() throws Exception {
        String dir = tempDir.resolve("state").toString();
        Path marker = tempDir.resolve("state").resolve(DeliveryStateMarker.fileName("node-1"));
        Files.createDirectories(marker.getParent());
        Process stranger = new ProcessBuilder("sleep", "30").start();
        try {
            String foreign = "node=node-1\npid=" + stranger.pid() + "\nstarted_at=2026-12-21T22:00:00Z\n"
                    + "updated_at=2026-12-21T23:00:00Z\npending=4\n";
            Files.writeString(marker, foreign);
            DeliveryStateMarker sharing = DeliveryStateMarker.open(dir, "node-1");

            assertThat(sharing.begin().kind()).isEqualTo(DeliveryStateMarker.Kind.CLEAN);
            assertThat(sharing.enabled()).isFalse();
            assertThat(Files.readString(marker)).isEqualTo(foreign);
        } finally {
            stranger.destroyForcibly();
        }
    }

    private static UserActivityWriter.DeliveryReport report(UUID lostId, String runId) {
        return new UserActivityWriter.DeliveryReport(
                UserActivityWriter.REASON_SHUTDOWN, Instant.parse("2026-12-21T23:00:00Z"), Instant.parse("2026-12-21T23:05:00Z"),
                3, 10, 2, false, "store down", 12, Instant.parse("2026-12-21T22:59:00Z"),
                java.util.Map.of(UserActivityType.USER_MUTATION.name(), 2),
                List.of(new UserActivityWriter.LostEvent(lostId, UserActivityType.USER_MUTATION.name(), "runs.create",
                        "alice", "run", runId, Instant.parse("2026-12-21T23:00:01Z"))),
                List.of(new UUID(0, 5)), null, null, 0);
    }

    /** Имя файла не зависит от знаков имени узла: два разных узла никогда не делят одну метку. */
    @Test
    void fileNameIsSafeAndDistinctPerNode() {
        String plain = DeliveryStateMarker.fileName("backend-1");
        assertThat(plain).startsWith("backend-1-").endsWith(".marker");
        assertThat(DeliveryStateMarker.fileName("a/b")).doesNotContain("/").isNotEqualTo(DeliveryStateMarker.fileName("a_b"));
        assertThat(DeliveryStateMarker.fileName("x".repeat(200))).matches("[A-Za-z0-9_-]{48}-[0-9a-f]{12}\\.marker");
    }

    /** Значение свойства метки: в файле двоеточия и знаки равенства экранированы, сравнивать надо прочитанное. */
    private String markerProperty(String dir, String node, String key) throws IOException {
        Properties marker = new Properties();
        try (InputStream input = Files.newInputStream(tempDir.resolve("state").resolve(DeliveryStateMarker.fileName(node)))) {
            marker.load(input);
        }
        return marker.getProperty(key);
    }

    private String read(String dir, String node) {
        try {
            return Files.readString(Path.of(dir).resolve(DeliveryStateMarker.fileName(node)));
        } catch (IOException unreadable) {
            throw new java.io.UncheckedIOException(unreadable);
        }
    }
}
