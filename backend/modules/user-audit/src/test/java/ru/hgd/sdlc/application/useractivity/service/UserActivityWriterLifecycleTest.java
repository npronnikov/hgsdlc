package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityWriterLifecycleTest {

    /** Писатель стартует раньше веб-сервера и останавливается позже него: слив очереди идёт после graceful shutdown. */
    @Test
    void writerStartsBeforeTheWebServerAndStopsAfterIt() {
        UserActivityWriter writer = new UserActivityWriter(events -> { }, new AuditUserActivityProperties());

        int webServerStart = org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE
                - 1_024;
        int gracefulShutdown = org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE;
        assertThat(writer.getPhase()).isLessThan(webServerStart).isLessThan(gracefulShutdown);
        assertThat(writer.getPhase()).isGreaterThan(org.springframework.context.SmartLifecycle.DEFAULT_PHASE - 8_192);
    }
}
