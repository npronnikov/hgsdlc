package ru.hgd.sdlc.application.serverstate.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Conditional;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimeStatusPort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerObservabilityTransport;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerLoad;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
@Conditional(WorkerExecutionMode.V2Schema.class)
public class WorkerLiveObservability {
    private final ServerMetricSampleRepository samples;
    private final WorkerRouteDirectory routes;
    private final RunWorkerQueueRepository queue;
    private final WorkerRegistryRepository registry;
    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final WorkerObservabilityTransport transport;
    private final AcpRuntimeStatusPort acp;
    private final ObjectProvider<ThreadPoolTaskExecutor> executor;
    private final DiskSpacePort disks;
    private final ClockPort clock;

    public WorkerLiveObservability(ServerMetricSampleRepository samples, WorkerRouteDirectory routes,
            RunWorkerQueueRepository queue, WorkerRegistryRepository registry, ObjectProvider<WorkerRegistrationSession> registration,
            WorkerObservabilityTransport transport, AcpRuntimeStatusPort acp,
            @Qualifier("applicationTaskExecutor") ObjectProvider<ThreadPoolTaskExecutor> executor,
            DiskSpacePort disks, ClockPort clock) {
        this.samples = samples;
        this.routes = routes;
        this.queue = queue;
        this.registry = registry;
        this.registration = registration;
        this.transport = transport;
        this.acp = acp;
        this.executor = executor;
        this.disks = disks;
        this.clock = clock;
    }

    public Map<String, WorkerLoad> loads() {
        var loads = samples.findWorkerLoads();
        var queued = queue.countReadyByWorker(loads.stream().map(WorkerLoad::workerId).toList());
        return loads.stream().map(load -> new WorkerLoad(load.workerId(), queued.getOrDefault(load.workerId(), 0L),
                        load.runningRuns(), load.configuredCapacity()))
                .collect(Collectors.toUnmodifiableMap(WorkerLoad::workerId, Function.identity()));
    }

    public WorkerObservation<AcpRuntimeStatusSnapshot> acp(String workerId, String authorization) {
        var target = onlineWorker(workerId);
        return isLocal(target) ? localAcp(target) : transport.acp(route(target), authorization);
    }

    public WorkerObservation<DiskSpaceInfo> disk(String workerId, String authorization) {
        var target = onlineWorker(workerId);
        return isLocal(target) ? localDisk(target) : transport.disk(route(target), authorization);
    }

    public Optional<Identity> localLogWorker(String workerId) {
        var target = onlineWorker(workerId);
        if (!isLocal(target)) {
            return Optional.empty();
        }
        requireCurrent(target);
        return Optional.of(target);
    }

    public InputStream remoteLogs(String workerId, String authorization) {
        return transport.logs(route(onlineWorker(workerId)), authorization);
    }

    public WorkerObservation<AcpRuntimeStatusSnapshot> localAcp(Identity target) {
        return observe(target, () -> {
            var snapshot = acp.snapshot();
            var pool = executor.getIfAvailable();
            return pool == null ? snapshot : snapshot.withConfiguredThreads(pool.getCorePoolSize());
        });
    }

    public WorkerObservation<DiskSpaceInfo> localDisk(Identity target) {
        return observe(target, () -> {
            var current = registry.findByWorkerId(target.workerId())
                    .filter(entry -> entry.registration().identity().equals(target))
                    .orElseThrow(this::unavailable);
            var space = disks.of(Path.of(current.registration().workspaceRoot()));
            return new DiskSpaceInfo(space.usableBytes(), space.totalBytes());
        });
    }

    public Identity addressedWorker(String workerId, UUID incarnationId) {
        validateId(workerId);
        if (incarnationId == null) {
            throw new ValidationException("incarnation_id is required");
        }
        return new Identity(workerId, incarnationId);
    }

    public boolean isCurrent(Identity target) {
        var local = registration.getIfAvailable();
        return local != null && target.equals(local.identity()) && local.canAccessOwnedWorkspace()
                && samples.findWorker(target.workerId()).filter(worker -> worker.online()
                        && target.incarnationId().equals(worker.incarnationId())).isPresent();
    }

    public void requireCurrent(Identity target) {
        if (!isCurrent(target)) {
            throw unavailable();
        }
    }

    private <T> WorkerObservation<T> observe(Identity target, Supplier<T> read) {
        requireCurrent(target);
        T value = read.get();
        var capturedAt = clock.now();
        requireCurrent(target);
        return new WorkerObservation<>(target.workerId(), target.incarnationId(), capturedAt, value);
    }

    private Identity onlineWorker(String workerId) {
        validateId(workerId);
        var worker = samples.findWorker(workerId).filter(row -> row.online()).orElseThrow(this::unavailable);
        return new Identity(worker.workerId(), worker.incarnationId());
    }

    private boolean isLocal(Identity identity) {
        var local = registration.getIfAvailable();
        return local != null && identity.equals(local.identity());
    }

    private Route route(Identity target) {
        var observed = routes.lookup(target.workerId()).orElseThrow(this::unavailable);
        if (!observed.identity().equals(target)) {
            routes.refreshAfterMismatch(observed.identity());
            observed = routes.lookup(target.workerId()).orElseThrow(this::unavailable);
        }
        if (!observed.identity().equals(target)) {
            throw unavailable();
        }
        return observed;
    }

    private static void validateId(String workerId) {
        if (workerId == null || workerId.isBlank() || workerId.length() > 160) {
            throw new ValidationException("worker_id must contain between 1 and 160 characters");
        }
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The selected worker is unavailable");
    }
}
