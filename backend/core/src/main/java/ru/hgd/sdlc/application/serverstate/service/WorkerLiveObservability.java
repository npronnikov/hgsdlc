package ru.hgd.sdlc.application.serverstate.service;

import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerObservability;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerObservabilityTransport;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerLoad;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Conditional(WorkerExecutionMode.V2Schema.class)
public class WorkerLiveObservability {
    private final ServerMetricSampleRepository samples;
    private final WorkerRouteDirectory routes;
    private final RunWorkerQueueRepository queue;
    private final Optional<LocalWorkerObservability> local;
    private final WorkerObservabilityTransport transport;

    public WorkerLiveObservability(ServerMetricSampleRepository samples, WorkerRouteDirectory routes,
            RunWorkerQueueRepository queue, Optional<LocalWorkerObservability> local,
            WorkerObservabilityTransport transport) {
        this.samples = samples;
        this.routes = routes;
        this.queue = queue;
        this.local = local;
        this.transport = transport;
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

    public WorkerObservation<List<SystemJobSchedule>> jobs(String workerId, String authorization) {
        var target = onlineWorker(workerId);
        return isLocal(target) ? localJobs(target) : transport.jobs(route(target), authorization);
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
        return local.orElseThrow(this::unavailable).acp(target);
    }

    public WorkerObservation<DiskSpaceInfo> localDisk(Identity target) {
        return local.orElseThrow(this::unavailable).disk(target);
    }

    public WorkerObservation<List<SystemJobSchedule>> localJobs(Identity target) {
        return local.orElseThrow(this::unavailable).jobs(target);
    }

    public Identity addressedWorker(String workerId, UUID incarnationId) {
        validateId(workerId);
        if (incarnationId == null) {
            throw new ValidationException("incarnation_id is required");
        }
        return new Identity(workerId, incarnationId);
    }

    public boolean isCurrent(Identity target) {
        return local.filter(probe -> probe.isCurrent(target)).isPresent();
    }

    public void requireCurrent(Identity target) {
        if (!isCurrent(target)) {
            throw unavailable();
        }
    }

    private Identity onlineWorker(String workerId) {
        validateId(workerId);
        var worker = samples.findWorker(workerId).filter(row -> row.online()).orElseThrow(this::unavailable);
        return new Identity(worker.workerId(), worker.incarnationId());
    }

    private boolean isLocal(Identity identity) {
        return local.filter(probe -> probe.isLocal(identity)).isPresent();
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
