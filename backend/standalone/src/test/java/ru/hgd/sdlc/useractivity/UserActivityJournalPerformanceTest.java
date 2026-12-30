package ru.hgd.sdlc.useractivity;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityQuery;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Производительность журнала действий на настоящей PostgreSQL в роли отдельной базы аудита:
 * база платформы остаётся встроенной, журнал живёт в контейнере — как в эксплуатации, где у аудита
 * своё подключение. Измеряет то, что видят бизнес-операции и читатели журнала: цену записи в нити
 * запроса, пропускную способность писателя, задержку до появления строки в базе, прочность под
 * всплеском событий и время чтения страницы на большом журнале.
 * <p>
 * Отдельная задача {@code auditPerformanceTest}: в общий прогон не входит — нужны Docker и несколько
 * минут. Пороги — {@link #LIMITS}: хуже порога тест падает. Фактические числа выводятся строками
 * {@code PERF <показатель>=<значение> <единица>} и отчётом {@code audit-performance/report.md}
 * в каталоге отчётов модуля.
 */
@Testcontainers(disabledWithoutDocker = true)
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
/** Потолок всего замера: нити нагрузки — служебные, но зависший писатель не должен держать сборку. */
@Timeout(value = 15, unit = TimeUnit.MINUTES)
class UserActivityJournalPerformanceTest {

    /**
     * Пороги: хуже них — падение. Ожидаемое на свободной машине (PostgreSQL в контейнере, Apple M4):
     * цена записи p99 около 0,8 мс, писатель около 7 тыс. событий/с, задержка p99 около 0,2 с, страница —
     * десятки миллисекунд. Пороги в 3–5 раз мягче: на занятой машине (параллельные сборки) писатель
     * падает до 2–3 тыс. событий/с, а тест должен ловить регрессию в разы, а не шум нагрузки.
     * Нижняя граница писателя — 2 тыс. событий/с: это нижний край диапазона, который заявлен
     * руководством (от 2 до 7 тыс. событий/с), ниже него руководство перестаёт быть верным.
     * Оба поиска — по идентификатору и по тексту — идут одним чтением всего журнала (подстрока по
     * колонкам плюс точное совпадение по индексу ссылок), поэтому их пороги равны.
     */
    static final Map<String, Limit> LIMITS = Map.ofEntries(
            Map.entry("caller_p99_us", new Limit(5_000, "us", false)),
            Map.entry("caller_max_ms", new Limit(200, "ms", false)),
            Map.entry("sustained_events_per_s", new Limit(2_000, "events/s", true)),
            Map.entry("delivery_p99_ms", new Limit(2_000, "ms", false)),
            Map.entry("burst_loss", new Limit(0, "events", false)),
            Map.entry("first_page_p95_ms", new Limit(300, "ms", false)),
            Map.entry("deep_page_p95_ms", new Limit(300, "ms", false)),
            Map.entry("user_filter_p95_ms", new Limit(300, "ms", false)),
            Map.entry("entity_ref_p95_ms", new Limit(300, "ms", false)),
            // свободный текст ищется подстрокой по всем строкам — база читает журнал целиком; на 200 тыс. строк это секунды
            Map.entry("search_by_id_p95_ms", new Limit(5_000, "ms", false)),
            Map.entry("search_by_text_p95_ms", new Limit(5_000, "ms", false)));

    // В облегчённом режиме пять этапов вместе записывают 7 000 событий.
    private static final boolean LIGHT_LOAD = Boolean.parseBoolean(System.getProperty("audit.performance.light", "true"));
    private static final int WARMUP_EVENTS = LIGHT_LOAD ? 500 : 2_000;
    private static final int CALLER_SAMPLES = LIGHT_LOAD ? 1_000 : 20_000;
    /** Темп, в который запись не упирается в писателя: цена записи для бизнеса измеряется без обратного давления. */
    private static final int PACED_EVENTS_PER_SECOND = 1_000;
    /** Темп устойчивой нагрузки, на котором меряется задержка до строки в базе. */
    private static final int PACED_LOAD_EVENTS_PER_SECOND = 2_000;
    private static final int PACED_LOAD_SECONDS = LIGHT_LOAD ? 1 : 15;
    private static final int LOAD_EVENTS = LIGHT_LOAD ? 2_000 : 60_000;
    private static final int LOAD_THREADS = 4;
    private static final int PROBE_EVERY = 100;
    private static final int PROBE_TICK_MILLIS = 2;
    private static final int BURST_EVENTS = LIGHT_LOAD ? 1_500 : 30_000;
    private static final int BULK_ROWS = 200_000;
    private static final int BULK_BATCH = 2_000;
    private static final int READ_WARMUP = 5;
    private static final int READ_SAMPLES = 40;
    private static final int PAGE_SIZE = 50;
    private static final UUID PROJECT = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String SCHEDULE = "5e9635bc-9431-4c58-9a56-000000000001";
    /** Отбор по пользователю, сущности и поиском закрыт администратору: журнал с ними читает аудитор — целыми строками. */
    private static final User AUDITOR = User.builder().id(UUID.randomUUID()).username("perf-auditor")
            .displayName("Performance Auditor").enabled(true).globalRole(GlobalRole.AUDITOR).build();

    @Container
    static final PostgreSQLContainer<?> AUDIT_DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Map<String, Measurement> RESULTS = new LinkedHashMap<>();

    @DynamicPropertySource
    static void auditDatabase(DynamicPropertyRegistry registry) {
        registry.add("user-audit.store.url", AUDIT_DATABASE::getJdbcUrl);
        registry.add("user-audit.store.username", AUDIT_DATABASE::getUsername);
        registry.add("user-audit.store.password", AUDIT_DATABASE::getPassword);
    }

    @Autowired
    private UserActivityRecorder recorder;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private UserActivityEventSink sink;
    @Autowired
    private UserActivityRepository repository;
    @Autowired
    private UserActivityQueryService queryService;
    @Autowired
    private AuditStore auditStore;

    @Test
    @Order(1)
    void writePathKeepsTheCallerFastAndLosesNothingUnderLoadAndBurst() throws Exception {
        long rowsBefore = repository.countAll();
        long expectedRows = rowsBefore;

        // прогрев: первый вызов платит за загрузку классов и настроек, а не за журнал
        for (int i = 0; i < WARMUP_EVENTS; i++) {
            recorder.record(mutation(i));
        }
        expectedRows += WARMUP_EVENTS;
        awaitRows(expectedRows);

        // цена записи для бизнеса в темпе, который писатель успевает: сколько нить запроса тратит на recorder.record
        long[] caller = new long[CALLER_SAMPLES];
        long interval = 1_000_000_000L / PACED_EVENTS_PER_SECOND;
        long next = System.nanoTime();
        for (int i = 0; i < CALLER_SAMPLES; i++) {
            long start = System.nanoTime();
            recorder.record(mutation(i));
            caller[i] = System.nanoTime() - start;
            next += interval;
            if (next > System.nanoTime()) {
                java.util.concurrent.locks.LockSupport.parkNanos(next - System.nanoTime());
            }
        }
        expectedRows += CALLER_SAMPLES;
        awaitRows(expectedRows);
        measure("caller_p50_us", percentile(caller, 50) / 1_000.0);
        measure("caller_p99_us", percentile(caller, 99) / 1_000.0);
        measure("caller_max_ms", Arrays.stream(caller).max().orElse(0L) / 1_000_000.0);

        // задержка до строки в базе под устойчивой нагрузкой, которую писатель успевает: каждое сотое событие — зонд
        int pacedEvents = PACED_LOAD_EVENTS_PER_SECOND * PACED_LOAD_SECONDS;
        List<Probe> probes = new CopyOnWriteArrayList<>();
        AtomicLong sequence = new AtomicLong(CALLER_SAMPLES);
        try (Watcher watcher = new Watcher(probes)) {
            CountDownLatch pacedDone = new CountDownLatch(LOAD_THREADS);
            for (int thread = 0; thread < LOAD_THREADS; thread++) {
                Thread loadThread = new Thread(() -> {
                    try {
                        pace(pacedEvents / LOAD_THREADS, sequence, probes,
                                1_000_000_000L * LOAD_THREADS / PACED_LOAD_EVENTS_PER_SECOND);
                    } finally {
                        pacedDone.countDown();
                    }
                });
                loadThread.setDaemon(true);
                loadThread.start();
            }
            assertThat(pacedDone.await(2, TimeUnit.MINUTES)).isTrue();
            expectedRows += pacedEvents;
            awaitRows(expectedRows);

            // предел писателя: те же нити без пауз
            long loadStarted = System.nanoTime();
            CountDownLatch done = new CountDownLatch(LOAD_THREADS);
            for (int thread = 0; thread < LOAD_THREADS; thread++) {
                Thread burstThread = new Thread(() -> {
                    try {
                        pace(LOAD_EVENTS / LOAD_THREADS, sequence, probes, 0);
                    } finally {
                        done.countDown();
                    }
                });
                burstThread.setDaemon(true);
                burstThread.start();
            }
            assertThat(done.await(2, TimeUnit.MINUTES)).isTrue();
            expectedRows += LOAD_EVENTS;
            awaitRows(expectedRows);
            double loadSeconds = (System.nanoTime() - loadStarted) / 1e9;
            measure("sustained_events_per_s", Math.round(LOAD_EVENTS / loadSeconds));
        }
        long[] delivery = probes.stream().filter(Probe::paced).mapToLong(Probe::latencyNanos).toArray();
        assertThat(delivery).hasSize(pacedEvents / PROBE_EVERY);
        measure("delivery_p50_ms", percentile(delivery, 50) / 1e6);
        measure("delivery_p99_ms", percentile(delivery, 99) / 1e6);
        long[] overload = probes.stream().filter(probe -> !probe.paced()).mapToLong(Probe::latencyNanos).toArray();
        measure("overload_delivery_p99_ms", overload.length == 0 ? 0 : percentile(overload, 99) / 1e6);

        // всплеск: одна нить без пауз
        long burstStarted = System.nanoTime();
        long[] burstCaller = new long[BURST_EVENTS];
        for (int i = 0; i < BURST_EVENTS; i++) {
            long start = System.nanoTime();
            recorder.record(mutation(sequence.getAndIncrement()));
            burstCaller[i] = System.nanoTime() - start;
        }
        long burstCallerMillis = (System.nanoTime() - burstStarted) / 1_000_000;
        expectedRows += BURST_EVENTS;
        awaitRows(expectedRows);
        measure(LIGHT_LOAD ? "burst_1500_caller_ms" : "burst_30k_caller_ms", burstCallerMillis);
        measure("burst_caller_p99_ms", percentile(burstCaller, 99) / 1e6);
        measure("burst_loss", writer.lostCount());
        measure("writer_failed", writer.failedCount());

        assertThat(writer.lostCount()).isZero();
        // после нагрузки все записанные события на месте
        assertThat(repository.countAll()).isGreaterThanOrEqualTo(expectedRows);
        assertWithinLimits();
    }

    /** Пишет {@code count} событий с зондом в каждом сотом; {@code intervalNanos} больше нуля — пишет в заданный темп. */
    private void pace(int count, AtomicLong sequence, List<Probe> probes, long intervalNanos) {
        long next = System.nanoTime();
        for (int i = 0; i < count; i++) {
            long index = sequence.getAndIncrement();
            Probe probe = index % PROBE_EVERY == 0 ? new Probe(runId(index), intervalNanos > 0) : null;
            if (probe != null) {
                probe.beforeRecord();
                probes.add(probe);
            }
            recorder.record(mutation(index));
            if (probe != null) {
                probe.recorded();
            }
            if (intervalNanos > 0) {
                next += intervalNanos;
                if (next > System.nanoTime()) {
                    java.util.concurrent.locks.LockSupport.parkNanos(next - System.nanoTime());
                }
            }
        }
    }

    /**
     * Не зависит от порядка и от теста записи: сам доводит журнал до {@link #BULK_ROWS} строк и читает
     * только строки своей загрузки; от чужих строк ему важен лишь итоговый счётчик.
     */
    @Test
    @Order(2)
    void journalPageIsReadFastOnTwoHundredThousandRows() throws Exception {
        long missing = BULK_ROWS - repository.countAll();
        if (missing > 0) {
            long bulkStarted = System.nanoTime();
            List<UserActivityEvent> batch = new ArrayList<>(BULK_BATCH);
            for (long i = 0; i < missing; i++) {
                batch.add(bulkEvent(i));
                if (batch.size() == BULK_BATCH) {
                    sink.append(List.copyOf(batch));
                    batch.clear();
                }
            }
            if (!batch.isEmpty()) {
                sink.append(List.copyOf(batch));
            }
            measure("bulk_load_events_per_s", Math.round(missing / ((System.nanoTime() - bulkStarted) / 1e9)));
        }
        assertThat(repository.countAll()).isGreaterThanOrEqualTo(BULK_ROWS);
        // статистика планировщика — как после автоочистки в эксплуатации: без неё PostgreSQL сортирует всю таблицу
        if ("PostgreSQL".equalsIgnoreCase(auditStore.jdbc().execute(
                (org.springframework.jdbc.core.ConnectionCallback<String>) connection -> connection.getMetaData().getDatabaseProductName()))) {
            auditStore.jdbc().execute("analyze audit.user_activity_events");
            auditStore.jdbc().execute("analyze audit.user_activity_event_refs");
        }

        // каждая сотая строка загрузки называет одну и ту же ссылку: по ней ищет чтение «событие ссылается на сущность»
        UUID referenced = runIdOf("bulk-42");
        measureReads("first_page_p95_ms", UserActivityQuery.builder().page(0).size(PAGE_SIZE).build());
        measureReads("deep_page_p95_ms", UserActivityQuery.builder().page(200).size(PAGE_SIZE).build());
        measureReads("user_filter_p95_ms", UserActivityQuery.builder().userId("perf-bulk-7").page(0).size(PAGE_SIZE).build());
        measureReads("entity_ref_p95_ms", UserActivityQuery.builder().entityType("run").entityId(referenced.toString())
                .page(0).size(PAGE_SIZE).build());
        // подстрочный поиск читает весь журнал: слово-идентификатор добавляет к нему ветку индекса ссылок
        measureReads("search_by_text_p95_ms", UserActivityQuery.builder().search("perf-flow")
                .page(0).size(PAGE_SIZE).build());
        measureReads("search_by_id_p95_ms", UserActivityQuery.builder().search(referenced.toString())
                .page(0).size(PAGE_SIZE).build());
        assertWithinLimits();
    }

    /** Отчёт пишется до проверки: при падении фактические числа остаются в файле. */
    private static void assertWithinLimits() {
        writeReport();
        assertThat(RESULTS.values().stream().filter(measurement -> !measurement.passed())
                .map(measurement -> measurement.line()).toList())
                .as("показатели журнала хуже порога").isEmpty();
    }

    private void measureReads(String name, UserActivityQuery query) {
        for (int i = 0; i < READ_WARMUP; i++) {
            queryService.list(query, AUDITOR);
        }
        long[] samples = new long[READ_SAMPLES];
        for (int i = 0; i < READ_SAMPLES; i++) {
            long start = System.nanoTime();
            assertThat(queryService.list(query, AUDITOR).items()).isNotEmpty();
            samples[i] = System.nanoTime() - start;
        }
        measure(name, percentile(samples, 95) / 1e6);
    }

    private void awaitRows(long expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
        long rows;
        while ((rows = repository.countAll()) < expected) {
            if (System.nanoTime() > deadline) {
                writeReport();
                throw new AssertionError("journal did not receive " + expected + " rows: " + rows
                        + ", pending=" + writer.pendingCount() + ", failed=" + writer.failedCount()
                        + ", lost=" + writer.lostCount());
            }
            Thread.sleep(20);
        }
    }

    private static void measure(String name, double value) {
        Limit limit = LIMITS.get(name);
        boolean passed = limit == null || limit.allows(value);
        Measurement measurement = new Measurement(name, value, limit, passed);
        RESULTS.put(name, measurement);
        System.out.println("PERF " + measurement.line());
    }

    private static String runId(long index) {
        return UUID.nameUUIDFromBytes(("run-" + index).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static UUID runIdOf(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    private static UserActivityRecord mutation(long index) {
        return UserActivityRecord.builder()
                .type(UserActivityType.USER_MUTATION)
                .action(index % 2 == 0 ? "projects.update" : "runs.cancel")
                .userId("perf-user-" + index % 50)
                .displayName("Performance User")
                .entityType("run")
                .entityId(runId(index))
                .entityTitle("perf-flow@1.0")
                .projectId(PROJECT)
                .details(Map.of("run_id", runId(index), "schedule_id", SCHEDULE))
                .context(new ActivityRequestContext("203.0.113.42", "perf/1", "POST",
                        "/api/runs/" + index + "/cancel", UUID.randomUUID().toString(), 200))
                .build();
    }

    /** Строка массовой загрузки — действие пользователя над запуском того же вида, что и {@link #mutation} на пути записи. */
    private static UserActivityEvent bulkEvent(long index) {
        UUID run = index % 100 == 42 ? runIdOf("bulk-42") : runIdOf("bulk-" + index);
        return new UserActivityEvent(UserActivityEvent.SCHEMA_VERSION, UUID.randomUUID(), Instant.now(),
                "perf-bulk-" + index % 20, "Performance User " + index % 20, "USER_MUTATION",
                index % 2 == 0 ? "projects.update" : "runs.cancel", "run",
                UUID.nameUUIDFromBytes(("bulk-entity-" + index).getBytes(StandardCharsets.UTF_8)).toString(),
                "perf-flow@1.0", PROJECT, "SUCCESS", null, "203.0.113.42", "perf/1", "POST",
                "/api/runs/" + index + "/cancel", UUID.randomUUID().toString(), 200, null, false, 1,
                Map.of("run_id", run.toString(), "schedule_id", SCHEDULE), null, null, "perf-node", null);
    }

    private static long percentile(long[] values, int percent) {
        long[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil(percent / 100.0 * sorted.length) - 1))];
    }

    private static void writeReport() {
        StringBuilder report = new StringBuilder();
        report.append("# Производительность журнала действий\n\n");
        report.append("База аудита — PostgreSQL (контейнер), база платформы — встроенная. ")
                .append("Время: ").append(Instant.now()).append(".\n\n");
        report.append("Событий записи: ").append(WARMUP_EVENTS + CALLER_SAMPLES
                + PACED_LOAD_EVENTS_PER_SECOND * PACED_LOAD_SECONDS + LOAD_EVENTS + BURST_EVENTS).append(".\n\n");
        report.append("| Показатель | Значение | Единица | Порог | Итог |\n|---|---|---|---|---|\n");
        RESULTS.values().forEach(measurement -> report.append("| ").append(measurement.row()).append(" |\n"));
        try {
            Path directory = reportDirectory();
            Files.createDirectories(directory);
            Files.writeString(directory.resolve("report.md"), report.toString());
        } catch (IOException ex) {
            throw new IllegalStateException("performance report is not written", ex);
        }
    }

    /** Каталог отчётов модуля: задача запускается и от корня сборки, и от каталога модуля. */
    private static Path reportDirectory() {
        Path working = Path.of("").toAbsolutePath();
        return working.getFileName().toString().equals("standalone")
                ? working.resolve("build/reports/audit-performance")
                : working.resolve("standalone/build/reports/audit-performance");
    }

    record Limit(double value, String unit, boolean atLeast) {
        boolean allows(double measured) {
            return atLeast ? measured >= value : measured <= value;
        }

        String text() {
            return (atLeast ? "≥ " : "≤ ") + (long) value + " " + unit;
        }
    }

    record Measurement(String name, double value, Limit limit, boolean passed) {
        String unit() {
            return limit != null ? limit.unit() : name.endsWith("_ms") ? "ms"
                    : name.endsWith("_us") ? "us" : name.endsWith("_per_s") ? "events/s" : "events";
        }

        String line() {
            return name + "=" + formatted() + " " + unit() + (limit != null ? " limit=" + limit.text() : "")
                    + (passed ? "" : " FAILED");
        }

        String row() {
            return name + " | " + formatted() + " | " + unit() + " | " + (limit != null ? limit.text() : "—") + " | "
                    + (passed ? "ok" : "**FAILED**");
        }

        String formatted() {
            return String.format(Locale.ROOT, value == Math.rint(value) ? "%.0f" : "%.1f", value);
        }
    }

    /** Зонд: событие с отметкой записи; следящий поток замечает, когда строка стала видна в базе. */
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class Probe {
        private final String entityId;
        private final boolean paced;
        private volatile long enqueueStartedNanos;
        private volatile long recordedNanos;
        private volatile long visibleNanos;

        boolean paced() {
            return paced;
        }

        void beforeRecord() {
            enqueueStartedNanos = System.nanoTime();
        }

        void recorded() {
            recordedNanos = System.nanoTime();
        }

        long latencyNanos() {
            if (recordedNanos == 0 || visibleNanos == 0) {
                throw new AssertionError("probe " + entityId + " was not seen in the journal: recorded="
                        + (recordedNanos != 0) + ", visible=" + (visibleNanos != 0));
            }
            return visibleNanos - recordedNanos;
        }
    }

    /**
     * Следит за зондами: каждые {@value #PROBE_TICK_MILLIS} мс спрашивает базу, какие записанные
     * и ещё не увиденные зонды уже видны, и отмечает момент. Закрывается, когда записаны и видны все.
     */
    private final class Watcher implements AutoCloseable {
        private final List<Probe> probes;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final Thread thread;

        Watcher(List<Probe> probes) {
            this.probes = probes;
            thread = new Thread(this::watch, "journal-performance-probes");
            thread.setDaemon(true);
            thread.start();
        }

        private void watch() {
            while (!closed.get()) {
                List<String> outstanding = probes.stream().filter(probe -> probe.recordedNanos != 0 && probe.visibleNanos == 0)
                        .map(probe -> probe.entityId).toList();
                if (!outstanding.isEmpty()) {
                    String marks = String.join(",", java.util.Collections.nCopies(outstanding.size(), "?"));
                    long now = System.nanoTime();
                    List<String> visible = auditStore.jdbc().queryForList(
                            "select entity_id from audit.user_activity_events where entity_id in (" + marks + ")",
                            String.class, outstanding.toArray());
                    for (Probe probe : probes) {
                        if (probe.visibleNanos == 0 && visible.contains(probe.entityId)) {
                            probe.visibleNanos = now;
                        }
                    }
                }
                try {
                    Thread.sleep(PROBE_TICK_MILLIS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }

        @Override
        public void close() throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            // записаны и видны все зонды — иначе их задержка неизвестна и тест ниже объяснит это
            while (probes.stream().anyMatch(probe -> probe.visibleNanos == 0) && System.nanoTime() < deadline) {
                Thread.sleep(PROBE_TICK_MILLIS);
            }
            closed.set(true);
            thread.join(TimeUnit.SECONDS.toMillis(5));
        }
    }
}
