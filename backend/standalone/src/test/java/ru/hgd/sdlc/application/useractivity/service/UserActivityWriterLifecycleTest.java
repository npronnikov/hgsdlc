package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

/**
 * Повтор пакета, выгруженного на диск при прошлой остановке, идёт в контейнере: отчёт о нём
 * должен находить подписанта, где бы ни стоял повтор относительно создания бинов.
 */
class UserActivityWriterLifecycleTest {

    @TempDir
    Path spoolDirectory;

    @Test
    void reportAboutTheSpooledBatchReachesTheReporterSubscribedLater() throws Exception {
        UserActivityEvent spooled = event();
        Files.writeString(spoolDirectory.resolve("user-activity-spool-1-undelivered.ndjson"),
                UserActivityEventJson.write(spooled) + "\n");
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setSpoolDir(spoolDirectory.toString());
        List<UserActivityEvent> delivered = new CopyOnWriteArrayList<>();
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(UserActivityEventSink.class, () -> new UserActivityEventSink() {
                @Override
                public boolean joinsTransaction() {
                    return true;
                }

                @Override
                public void append(List<UserActivityEvent> events) {
                    delivered.addAll(events);
                }

                @Override
                public void appendInCallerTransaction(List<UserActivityEvent> events) {
                    delivered.addAll(events);
                }
            });
            context.registerBean(AuditUserActivityProperties.class, () -> properties);
            context.registerBean(UserActivityRecorder.class, () -> recorder);
            context.register(UserActivityWriter.class, AuditDeliveryReporter.class);
            context.refresh();

            // нить писателя относится к закрытому контексту
            await(() -> delivered.stream().anyMatch(event -> event.id().equals(spooled.id())));
            verify(recorder, timeout(5_000).times(1)).record(any());
        }

        assertThat(Files.list(spoolDirectory).count()).isZero();
    }

    /** Писатель стартует раньше веб-сервера и останавливается позже него: повтор выгрузки — до приёма запросов. */
    @Test
    void writerStartsBeforeTheWebServerAndStopsAfterIt() {
        UserActivityWriter writer = new UserActivityWriter(events -> { }, new AuditUserActivityProperties());

        int webServerStart = org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE
                - 1_024;
        int gracefulShutdown = org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE;
        assertThat(writer.getPhase()).isLessThan(webServerStart).isLessThan(gracefulShutdown);
        assertThat(writer.getPhase()).isGreaterThan(org.springframework.context.SmartLifecycle.DEFAULT_PHASE - 8_192);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(condition.getAsBoolean()).as("condition within 5 seconds").isTrue();
    }

    private static UserActivityEvent event() {
        return UserActivityEventMapper.toContract(ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity.builder()
                .id(UUID.randomUUID())
                .occurredAt(Instant.parse("2026-12-07T10:00:00Z"))
                .userId("alice")
                .eventType(UserActivityType.USER_MUTATION)
                .action("projects.update")
                .result(ActivityResult.SUCCESS)
                .build());
    }
}
