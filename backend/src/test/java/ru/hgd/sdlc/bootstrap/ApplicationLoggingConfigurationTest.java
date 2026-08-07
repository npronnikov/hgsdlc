package ru.hgd.sdlc.bootstrap;

import ch.qos.logback.classic.LoggerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LogFile;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ApplicationLoggingConfigurationTest {

    @TempDir
    Path tempDir;

    @Test
    void applicationWritesAppLogToConfiguredDirectory() throws IOException, InterruptedException {
        Path logDir = tempDir.resolve("logs");
        Path appLog = logDir.resolve("app.log");
        MockEnvironment environment = new MockEnvironment()
                .withProperty("logging.file.name", appLog.toString())
                .withProperty("logging.pattern.file", "%msg%n")
                .withProperty("logging.logback.rollingpolicy.file-name-pattern",
                        logDir.resolve("app.%d{yyyy-MM-dd}.%i.log").toString());

        LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());
        loggingSystem.cleanUp();
        try {
            loggingSystem.beforeInitialize();
            loggingSystem.initialize(new LoggingInitializationContext(environment), null, LogFile.get(environment));

            LoggerFactory.getLogger("application-logging-test").info("application_logging_test_marker");
            waitForLogLine(appLog, "application_logging_test_marker");

            assertTrue(Files.exists(appLog), "Expected app.log to be created");
            assertTrue(Files.readString(appLog, StandardCharsets.UTF_8).contains("application_logging_test_marker"));
        } finally {
            loggingSystem.cleanUp();
            if (LoggerFactory.getILoggerFactory() instanceof LoggerContext loggerContext) {
                loggerContext.stop();
            }
        }
    }

    private void waitForLogLine(Path appLog, String marker) throws IOException, InterruptedException {
        for (int i = 0; i < 20; i++) {
            if (Files.exists(appLog) && Files.readString(appLog, StandardCharsets.UTF_8).contains(marker)) {
                return;
            }
            Thread.sleep(100L);
        }
    }
}
