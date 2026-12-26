package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.support.GenericApplicationContext;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.adapters.plugin.shared.ExitEvidence;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicket;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.PreviousWriterFence;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun.Stage;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkerRuntimeCompositionTest {
    private static final URI ENDPOINT = URI.create("http://worker-0:8080");
    private static final String PROFILE = "qwen";
    private static final String REVISION_SETTING = "_internal.settings_revision";

    @TempDir
    Path volume;

    @Test
    void applicationConfigurationDefinesTheStandaloneWorkerDefaults() {
        new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                .run(context -> {
                    assertThat(context.getEnvironment().getProperty("hgsdlc.worker.standalone-id"))
                            .isEqualTo("@Solo");
                    assertThat(context.getEnvironment().getProperty("hgsdlc.worker.standalone-workspace-root"))
                            .isEqualTo(System.getProperty("user.home") + "/.hgsdlc/workspace");
                });
    }

    @Test
    @EnabledOnOs({OS.MAC, OS.LINUX})
    void localStandaloneCreatesAndReopensTheDefaultWorkspaceWithoutWorkerConfiguration() throws Exception {
        var supervisor = Files.writeString(volume.resolve("supervisor"), """
                #!/bin/sh
                test "$#" -eq 1 && test "$1" = self-check
                """);
        Files.setPosixFilePermissions(supervisor, PosixFilePermissions.fromString("rwx------"));
        var registry = mock(WorkerRegistryRepository.class);
        Path root = volume.resolve("workspace");
        var runner = new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(WorkerProcessConfiguration.class)
                .withPropertyValues("spring.profiles.active=local", "hgsdlc.worker.standalone-workspace-root=" + root,
                        "hgsdlc.process-supervisor.path=" + supervisor)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(WorkerRegistryRepository.class, () -> registry);
        Path marker = root.resolve(".hgsdlc-volume-id");
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var resources = context.getBean(WorkerProcessConfiguration.WorkerProcessResources.class);
            try (var lease = resources.lease()) {
                assertThat(resources.root()).isEqualTo(root.toRealPath());
                UUID.fromString(Files.readString(marker).trim());
                var identity = resources.processes().identity();
                assertThat(identity.workerId()).isEqualTo("@Solo");
                var registration = new Registration(identity, ENDPOINT, resources.root().toString(), PROFILE,
                        0, lease.workspaceBindingId());
                assertThat(registration.workspaceBindingId()).isNotNull();
                when(registry.findByWorkerId("@Solo")).thenReturn(Optional.of(
                        new Entry(registration, State.UNREACHABLE, Instant.now(), -1, false, null)));
            }
        });
        String persistedVolume = Files.readString(marker);
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var resources = context.getBean(WorkerProcessConfiguration.WorkerProcessResources.class);
            try (var lease = resources.lease()) {
                assertThat(Files.readString(marker)).isEqualTo(persistedVolume);
                assertThat(lease.workspaceBindingId()).isEqualTo(
                        registry.findByWorkerId("@Solo").orElseThrow().registration().workspaceBindingId());
            }
        });
    }

    @Test
    void standaloneRegistersItsDefaultEndpointWhenTheOverrideIsBlank() {
        var identity = new Identity("@Solo", UUID.randomUUID());
        var processes = mock(WorkerRunProcesses.class);
        var lease = mock(WorkerWorkspaceLease.class);
        var registry = mock(WorkerRegistryRepository.class);
        var resources = new WorkerProcessConfiguration.WorkerProcessResources(volume, lease, processes);
        var environment = new MockEnvironment().withProperty("hgsdlc.worker.standalone-endpoint", ENDPOINT.toString());
        when(processes.identity()).thenReturn(identity);
        when(lease.verifyMountedVolume()).thenReturn(true);
        when(registry.insertStarting(any(Registration.class))).thenReturn(true);

        new WorkerProcessConfiguration().workerRegistrationSession(resources, URI.create(""), PROFILE,
                registry, environment).registerStarting();

        verify(registry).insertStarting(new Registration(identity, ENDPOINT, volume.toString(), PROFILE, 0, null));
    }

    @Test
    void splitWorkerRequiresAnAgentProfileBeforeReadiness() {
        var resources = StandaloneTestEnvironment.processResources(volume, "worker-0");
        new ApplicationContextRunner().withUserConfiguration(WorkerProcessConfiguration.class)
                .withPropertyValues("hgsdlc.application.role=worker", "hgsdlc.worker.endpoint=" + ENDPOINT,
                        "hgsdlc.worker.execution-profile-key=" + PROFILE)
                .withInitializer(context -> {
                    var sources = context.getEnvironment().getPropertySources();
                    sources.remove("systemEnvironment");
                    sources.remove("systemProperties");
                    context.addBeanFactoryPostProcessor(factory ->
                            factory.registerSingleton("workerProcessResources", resources));
                })
                .withBean(WorkerRegistryRepository.class, () -> mock(WorkerRegistryRepository.class))
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("HGSDLC_AGENT_PROFILE_FILE is required for worker"));
    }

    @Test
    void splitWorkerRequiresAnExplicitId() {
        new ApplicationContextRunner().withUserConfiguration(WorkerProcessConfiguration.class)
                .withPropertyValues("HGSDLC_AGENT_PROFILE_FILE=" + StandaloneTestEnvironment.workerProfile(),
                        "HGSDLC_AGENT_AUTH_MODE=profile",
                        "hgsdlc.application.role=worker", "hgsdlc.worker.workspace-root=" + volume,
                        "hgsdlc.worker.workspace-volume-id=" + UUID.randomUUID())
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(WorkerRegistryRepository.class, () -> mock(WorkerRegistryRepository.class))
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("Set hgsdlc.worker.id for the worker role"));
    }

    @Test
    void startsWithExclusiveLeaseAndWaitsForSettingsBeforeDispatchingOwnedRuns() throws Exception {
        var identity = new Identity("worker-0", UUID.randomUUID());
        var volumeId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        var registry = mock(WorkerRegistryRepository.class);
        var queue = mock(RunWorkerQueueRepository.class);
        var settings = mock(SettingsRepository.class);
        var startupRecovery = mock(OwnedRunStartupRecovery.class);
        var platform = mock(ManagedProcessController.PlatformProcessGroups.class);
        when(settings.findById(REVISION_SETTING)).thenReturn(setting("17"));
        when(registry.insertStarting(any())).thenReturn(true);
        when(registry.markReady(identity, 17)).thenReturn(true);
        when(registry.beginDrain(identity)).thenReturn(true);
        when(startupRecovery.reconcileBeforeReady(identity)).thenReturn(true);
        var registration = new Registration(identity, ENDPOINT, volume.toRealPath().toString(), PROFILE, 0);
        var applied = new AtomicLong(-1);
        when(registry.findByWorkerId(identity.workerId())).thenAnswer(call -> Optional.of(
                new Entry(registration, State.STARTING, Instant.now(), applied.get(), false, null)));
        var dispatchWiring = new WorkerOwnedDispatchConfiguration();
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, identity.workerId());
                var controls = dispatchWiring.workerControlExecutor()) {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volumeId, identity.workerId(), new ObjectMapper());
            var previous = new LaunchTicket(volumeId, identity.workerId(), UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), volume.toRealPath(), null, null);
            tickets.persist(previous);
            when(platform.stopAndConfirm(eq(previous), any())).thenReturn(new ExitEvidence(true, ""));
            var processes = new WorkerRunProcesses(lease, volumeId, identity, new ManagedProcessController(tickets, platform));
            var resources = new WorkerProcessConfiguration.WorkerProcessResources(volume.toRealPath(), lease, processes);
            var session = new WorkerProcessConfiguration().workerRegistrationSession(
                    resources, ENDPOINT, PROFILE, registry, new MockEnvironment());
            var lifecycle = new WorkerSettingsConfiguration().workerRuntimeLifecycle(
                    session, processes, startupRecovery, registry, settings,
                    mock(WorkerSettingsApplier.class), mock(WorkerShutdownWork.class));
            var tasks = new ArrayDeque<Runnable>();
            var workspace = mock(OwnedRunWorkspacePreparation.class);
            var steps = mock(RunStepService.class);
            var publish = mock(RunPublishService.class);
            var acp = mock(AcpProcessLifecyclePort.class);
            var stops = mock(OwnedRunStopFinalizer.class);
            var callbacks = mock(OwnedExternalGateWorker.class);
            var activities = new WorkerProcessConfiguration().workerRunActivities(processes);
            assertThat(activities).isSameAs(processes.activities());
            var stages = dispatchWiring.ownedRunDispatchStages(workspace,
                    dispatchWiring.ownedRunStepAction(steps), publish,
                    callbacks);
            var dispatcher = dispatchWiring.createDispatcher(session, queue, tasks::add, null, () -> 8, processes,
                    stages, acp, stops, controls, activities);
            var dispatcherBeans = new StaticListableBeanFactory();
            var wake = new WorkerWakeConfiguration().localOwnedRunWakeAdapter(
                    dispatcherBeans.getBeanProvider(OwnedRunDispatcher.class));
            dispatcherBeans.addBean("ownedRunDispatcher", dispatcher);
            var created = dispatch(identity, queue, Stage.CREATED);

            lifecycle.run(null);
            wake.wake(created.runId());
            assertThat(tasks).isEmpty();
            assertThat(tickets.readAll()).isEmpty();
            verify(startupRecovery, never()).reconcileBeforeReady(any());
            verify(registry, never()).markReady(any(), eq(17L));

            applied.set(17);
            lifecycle.publishReadyIfSettingsApplied();
            var startup = inOrder(registry, platform, startupRecovery);
            startup.verify(registry).insertStarting(registration);
            startup.verify(platform).stopAndConfirm(eq(previous), any());
            startup.verify(startupRecovery).reconcileBeforeReady(identity);
            startup.verify(registry).markReady(identity, 17);

            var queued = dispatch(identity, queue, Stage.QUEUED);
            var publishing = dispatch(identity, queue, Stage.WAITING_PUBLISH);
            var callback = dispatch(identity, queue, Stage.WAITING_EXTERNAL_GATE);
            for (RunWork work : new RunWork[] {created, queued, publishing, callback}) {
                wake.wake(work.runId());
                tasks.remove().run();
            }
            verify(workspace).prepare(created);
            verify(steps).processOwnedTickStep(queued);
            verify(publish).publishOwned(publishing);
            verify(callbacks).process(callback);

            var stopping = dispatch(identity, queue, Stage.STOPPING);
            when(queue.findOwnedRun(identity, stopping.runId())).thenReturn(Optional.of(
                    new RunWorkerQueueRepository.OwnedRun(stopping, ru.hgd.sdlc.domain.execution.RunStatus.STOPPING)));
            wake.wake(stopping.runId());
            await().atMost(2, TimeUnit.SECONDS).untilAsserted(() -> verify(stops).finishStop(stopping));
            assertThatThrownBy(() -> processes.activities().enterWriter(stopping.runId()))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(tasks).isEmpty();

            lifecycle.beginDrain();
            verify(registry).beginDrain(identity);
            assertThat(session.acceptsWork()).isFalse();
            assertThat(session.canAccessOwnedWorkspace()).isTrue();
        }
    }

    @Test
    void managedWorkerPollsOperatorShutdownThroughTheRunQueue() {
        var dispatcher = mock(OwnedRunDispatcher.class);
        var lifecycle = mock(WorkerRuntimeLifecycle.class);
        try (var context = new GenericApplicationContext()) {
            context.refresh();
            var timers = new WorkerRuntimeTimersConfiguration().ownedWorkerTimers(mock(SettingsRepository.class),
                    mock(WorkerRegistrationSession.class), dispatcher, lifecycle,
                    context.getBeanProvider(WorkerModelDiscovery.class), mock(WorkerSettingsPolling.class),
                    new JobRegistry(context));
            try {
                assertThat(timers.getFixedDelayTaskList()).isEmpty();
                assertThat(timers.getTriggerTaskList()).hasSize(2);
                timers.getTriggerTaskList().forEach(task -> task.getRunnable().run());
                var order = inOrder(lifecycle, dispatcher);
                order.verify(lifecycle).pollOperatorShutdown();
                order.verify(dispatcher).poll(100);
            } finally {
                timers.destroy();
            }
        }
    }

    @Test
    void managedWorkerFailsBootIfTheMountedWorkspaceDoesNotMatch() throws Exception {
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), UUID.randomUUID().toString());
        new ApplicationContextRunner().withUserConfiguration(WorkerProcessConfiguration.class)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(WorkerRegistryRepository.class, () -> mock(WorkerRegistryRepository.class))
                .withPropertyValues("HGSDLC_AGENT_PROFILE_FILE=" + StandaloneTestEnvironment.workerProfile(),
                        "HGSDLC_AGENT_AUTH_MODE=profile",
                        "hgsdlc.application.role=worker",
                        "hgsdlc.worker.id=worker-0", "hgsdlc.worker.workspace-root=" + volume,
                        "hgsdlc.worker.workspace-volume-id=" + UUID.randomUUID(),
                        "hgsdlc.worker.process-cgroup=" + volume)
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("Worker workspace volume ID does not match the configured volume"));
    }

    @Test
    void legacyAdapterCannotBypassAnActiveSupervisorGeneration() throws Exception {
        var volumeId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), volumeId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, volumeId, "worker-0")) {
            var fence = new PreviousWriterFence(lease.launchDirectory().resolveSibling("generations"),
                    volumeId, "worker-0", new ObjectMapper());
            fence.recordActive(UUID.randomUUID());
        }

        new ApplicationContextRunner().withUserConfiguration(WorkerProcessConfiguration.class)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(WorkerRegistryRepository.class, () -> mock(WorkerRegistryRepository.class))
                .withPropertyValues("HGSDLC_AGENT_PROFILE_FILE=" + StandaloneTestEnvironment.workerProfile(),
                        "HGSDLC_AGENT_AUTH_MODE=profile",
                        "hgsdlc.application.role=worker",
                        "hgsdlc.worker.id=worker-0", "hgsdlc.worker.workspace-root=" + volume,
                        "hgsdlc.worker.workspace-volume-id=" + volumeId,
                        "hgsdlc.worker.process-cgroup=" + volume)
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("Process adapter cannot bypass an unresolved supervisor generation"));
    }

    @Test
    void apiPlacementRequiresTheCurrentRevisionAndHonorsWorkerFreshnessSetting() {
        var settings = mock(SettingsRepository.class);
        var requirements = new OwnedRunAdmissionConfiguration().ownedPlacementRequirements(PROFILE, settings);
        assertThatThrownBy(requirements::current).isInstanceOf(RunWorkerUnavailableException.class);
        when(settings.findById(REVISION_SETTING)).thenReturn(setting("17")).thenReturn(setting("18"));
        when(settings.findById("runtime.worker.heartbeat-stale-after")).thenReturn(setting("37s"));
        var first = requirements.current();
        assertThat(first.profileKey()).isEqualTo(PROFILE);
        assertThat(first.heartbeatTimeout()).isEqualTo(Duration.ofSeconds(37));
        assertThat(first.settingsRevision()).isEqualTo(17);
        assertThat(requirements.current().settingsRevision()).isEqualTo(18);
    }

    private RunWork dispatch(Identity identity, RunWorkerQueueRepository queue, Stage stage) {
        var work = new RunWork(UUID.randomUUID(), identity.workerId(), identity.incarnationId(), 1, "build", null);
        when(queue.findDispatchable(identity, work.runId())).thenReturn(Optional.of(new DispatchableRun(work, stage)));
        return work;
    }

    private Optional<SystemSetting> setting(String value) {
        return Optional.of(SystemSetting.builder().settingValue(value).build());
    }
}
