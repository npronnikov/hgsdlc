package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Передача недоставленного итога через метку состояния — в производительной связке: писатель собран
 * из настроек приложения (каталог состояния и имя узла — его свойства), слушатель итогов — репортёр
 * журнала, который пишет событие итога тем же писателем. Итог покидает метку только записанным
 * в хранилище: сразу, повтором или следующим запуском.
 */
class DeliveryReportHandoffTest {

    @TempDir
    Path stateDir;

    private final RecordingSink sink = new RecordingSink();

    @Test
    void reportLeavesTheMarkerOnlyWhenTheStoreHasAcceptedItsEvent() throws Exception {
        // остановка при неработающем хранилище: события потеряны, итог не принят — метка хранит его
        sink.down = true;
        Wired losing = wired("node-a");
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        losing.recorder().record(run(first));
        losing.recorder().record(run(second));
        losing.writer().shutdown();
        assertThat(markerFile()).exists();
        assertThat(marker()).contains("stop=report_pending").contains("reports=");
        assertThat(reports()).contains("\"reason\":\"shutdown\"").contains(first.toString()).contains(second.toString());

        // следующий запуск: хранилище всё ещё лежит — после старта метка не отдала итог
        Wired carrying = wired("node-a");
        assertThat(sink.delivered).isEmpty();
        assertThat(marker()).contains("reports=").doesNotContain("stop=");
        UUID third = UUID.randomUUID();
        carrying.recorder().record(run(third));
        carrying.writer().shutdown();
        assertThat(marker()).contains("stop=report_pending");
        // первый итог пережил остановку, к нему добавился второй — с событием самого первого итога и новым событием
        assertThat(reports()).contains(first.toString()).contains(second.toString()).contains(third.toString());

        // хранилище вернулось: третий запуск записывает события итогов — метка снята
        sink.down = false;
        Wired delivering = wired("node-a");
        List<UserActivityEvent> written = sink.delivered.stream().flatMap(List::stream).toList();
        assertThat(written).extracting(UserActivityEvent::eventType)
                .containsOnly(UserActivityType.AUDIT_DELIVERY_FAILED.name());
        // потерянные события названы внутри событий итогов и сами повторно не доставляются
        assertThat(written).extracting(UserActivityEvent::id).doesNotContain(first, second, third);
        delivering.writer().shutdown();
        try (Stream<Path> files = Files.list(stateDir)) {
            assertThat(files).isEmpty();
        }
    }

    private static UserActivityRecord run(UUID id) {
        return UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).action("runs.create")
                .userId("alice").entityType("run").entityId(id.toString()).build();
    }

    /** Писатель из свойств приложения и подписанный на его итоги репортёр журнала. */
    private Wired wired(String node) {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setQueueCapacity(100);
        properties.setBatchMaxSize(50);
        properties.setShutdownFlushMillis(60);
        properties.setStateDir(stateDir.toString());
        properties.setSourceNode(node);
        UserActivityWriter writer = new UserActivityWriter(sink, properties);
        UserActivitySettingsCache settings = mock(UserActivitySettingsCache.class);
        when(settings.isEnabled(any())).thenReturn(true);
        ClockPort clock = Instant::now;
        DefaultUserActivityRecorder recorder = new DefaultUserActivityRecorder(settings,
                new DefaultActivityDetailsSanitizer(new ObjectMapper()), mock(ActivityRequestContextPort.class),
                writer, clock, properties);
        new AuditDeliveryReporter(writer, recorder).subscribe();
        writer.start();
        return new Wired(writer, recorder);
    }

    private record Wired(UserActivityWriter writer, DefaultUserActivityRecorder recorder) {
    }

    private Path markerFile() throws IOException {
        try (Stream<Path> files = Files.list(stateDir)) {
            return files.filter(path -> path.getFileName().toString().endsWith(".marker")).findFirst()
                    .orElseThrow(() -> new AssertionError("no marker in " + stateDir));
        }
    }

    private String marker() throws IOException {
        return Files.readString(markerFile());
    }

    /** Итоги из метки: в файле двоеточия экранированы, сравнивать надо прочитанное значение. */
    private String reports() throws IOException {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(markerFile())) {
            properties.load(input);
        }
        return properties.getProperty("reports", "");
    }

    /** Адаптер хранилища, который помнит принятые батчи и отказывает, пока «лежит». */
    private static final class RecordingSink implements UserActivityEventSink {
        private final List<List<UserActivityEvent>> delivered = new CopyOnWriteArrayList<>();
        private volatile boolean down;

        @Override
        public void append(List<UserActivityEvent> events) {
            if (down) {
                throw new IllegalStateException("store down");
            }
            delivered.add(events);
        }
    }
}
