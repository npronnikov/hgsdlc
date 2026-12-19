package ru.hgd.sdlc.application.serverstate.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimeStatusPort;
import ru.hgd.sdlc.application.execution.port.in.WorkerRegistrationQueries;
import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries.WorkerIdentity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.RunExecutionPool;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerObservability;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

public final class WorkerObservabilityProbe implements LocalWorkerObservability {
    private final WorkerRegistrationSession registration;
    private final WorkerRegistrationQueries registry;
    private final ServerMetricStore samples;
    private final AcpRuntimeStatusPort acp;
    private final ObjectProvider<ThreadPoolTaskExecutor> executor;
    private final ObjectProvider<RunExecutionPool> runPool;
    private final DiskSpacePort disks;
    private final ClockPort clock;
    private final Supplier<List<SystemJobSchedule>> jobs;

    public WorkerObservabilityProbe(WorkerRegistrationSession registration, WorkerRegistrationQueries registry,
            ServerMetricStore samples, AcpRuntimeStatusPort acp,
            ObjectProvider<ThreadPoolTaskExecutor> executor, DiskSpacePort disks, ClockPort clock,
            Supplier<List<SystemJobSchedule>> jobs) {
        this(registration, registry, samples, acp, executor, null, disks, clock, jobs);
    }

    public WorkerObservabilityProbe(WorkerRegistrationSession registration, WorkerRegistrationQueries registry,
            ServerMetricStore samples, AcpRuntimeStatusPort acp,
            ObjectProvider<ThreadPoolTaskExecutor> executor, ObjectProvider<RunExecutionPool> runPool,
            DiskSpacePort disks, ClockPort clock, Supplier<List<SystemJobSchedule>> jobs) {
        this.registration = registration;
        this.registry = registry;
        this.samples = samples;
        this.acp = acp;
        this.executor = executor;
        this.runPool = runPool;
        this.disks = disks;
        this.clock = clock;
        this.jobs = jobs;
    }

    @Override
    public boolean isLocal(WorkerIdentity identity) {
        return ownerIdentity(identity).equals(registration.identity());
    }

    @Override
    public boolean isCurrent(WorkerIdentity identity) {
        return isLocal(identity) && registration.canAccessOwnedWorkspace()
                && samples.findWorker(identity.workerId()).filter(worker -> worker.online()
                        && identity.incarnationId().equals(worker.incarnationId())).isPresent();
    }

    @Override
    public WorkerObservation<AcpRuntimeStatusSnapshot> acp(WorkerIdentity identity) {
        return observe(identity, () -> {
            var snapshot = acp.snapshot();
            var ownedPool = runPool == null ? null : runPool.getIfAvailable();
            if (ownedPool != null) {
                return snapshot.withConfiguredThreads(ownedPool.capacity());
            }
            var pool = executor.getIfAvailable();
            return pool == null ? snapshot : snapshot.withConfiguredThreads(pool.getCorePoolSize());
        });
    }

    @Override
    public WorkerObservation<DiskSpaceInfo> disk(WorkerIdentity identity) {
        return observe(identity, () -> {
            var current = registry.findByWorkerId(identity.workerId())
                    .filter(entry -> entry.registration().identity().equals(ownerIdentity(identity)))
                    .orElseThrow(this::unavailable);
            var space = disks.of(Path.of(current.registration().workspaceRoot()));
            return new DiskSpaceInfo(space.usableBytes(), space.totalBytes());
        });
    }

    @Override
    public WorkerObservation<List<SystemJobSchedule>> jobs(WorkerIdentity identity) {
        return observe(identity, jobs);
    }

    private <T> WorkerObservation<T> observe(WorkerIdentity identity, Supplier<T> read) {
        requireCurrent(identity);
        T value = read.get();
        var capturedAt = clock.now();
        requireCurrent(identity);
        return new WorkerObservation<>(identity.workerId(), identity.incarnationId(), capturedAt, value);
    }

    private static Identity ownerIdentity(WorkerIdentity identity) {
        return new Identity(identity.workerId(), identity.incarnationId());
    }

    private void requireCurrent(WorkerIdentity identity) {
        if (!isCurrent(identity)) {
            throw unavailable();
        }
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The selected worker is unavailable");
    }
}
