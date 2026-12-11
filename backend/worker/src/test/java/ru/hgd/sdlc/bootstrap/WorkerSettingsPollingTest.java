package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerSettingsPollingTest {
    @Test
    void firstPollWaitsForSingletonInitialization() throws InterruptedException {
        var settings = mock(SettingsRepository.class);
        var firstPoll = new CountDownLatch(1);
        when(settings.findById(anyString())).thenAnswer(call -> {
            firstPoll.countDown();
            return Optional.empty();
        });

        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(WorkerSettingsPolling.class, () -> new WorkerSettingsPolling(() -> {}, settings, "60s"));
            context.registerBean("settingsPolledDuringInitialization", Boolean.class, () -> {
                try {
                    return firstPoll.await(1, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(stopped);
                }
            });
            context.refresh();

            assertThat(context.getBean("settingsPolledDuringInitialization", Boolean.class)).isFalse();
            assertThat(firstPoll.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
