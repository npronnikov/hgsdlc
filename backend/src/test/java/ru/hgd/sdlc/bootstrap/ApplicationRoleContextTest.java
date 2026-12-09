package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.TransientDataAccessResourceException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApplicationRoleContextTest {
    @Test
    void apiRefreshesWorkerRoutesWithoutTrafficAndRecoversAfterRegistryFailure() {
        var registry = mock(WorkerRegistryRepository.class);
        var settings = mock(SystemSettingStore.class);
        var replacement = new Route(new Identity("worker-0", UUID.randomUUID()),
                URI.create("http://worker-0.replaced:8080"), State.DRAINING);
        var attempts = new AtomicInteger();
        var refreshed = new CountDownLatch(1);
        when(settings.findSetting("runtime.worker.registry-refresh-interval"))
                .thenReturn(Optional.of(SystemSetting.builder().settingValue("100ms").build()));
        when(registry.findRoutes()).thenAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                throw new TransientDataAccessResourceException("Registry temporarily unavailable");
            }
            refreshed.countDown();
            return List.of(replacement);
        });
        new ApplicationContextRunner().withUserConfiguration(WorkerOwnerReadConfiguration.class)
                .withPropertyValues("hgsdlc.application.role=api")
                .withBean(WorkerRegistryRepository.class, () -> registry)
                .withBean(RunWorkerQueueRepository.class, () -> mock(RunWorkerQueueRepository.class))
                .withBean(SystemSettingStore.class, () -> settings)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .run(context -> {
                    assertThat(refreshed.await(Duration.ofSeconds(3).toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                    assertThat(context.getBean(WorkerRouteDirectory.class).lookup("worker-0")).contains(replacement);
                });
    }

    @Test
    void unknownRoleFailsBeforeTheApplicationStarts() {
        assertThatThrownBy(() -> {
            try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class)
                    .profiles("test")
                    .run("--server.port=0", "--hgsdlc.application.role=unknown")) {
                // Close the context if role validation failed to stop startup.
            }
        }).hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasStackTraceContaining("hgsdlc.application.role")
                .hasStackTraceContaining("standalone, api, worker");
    }
}
