package ru.hgd.sdlc.adapters.rest.runtime;

import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;

import java.util.List;

final class RuntimeMonitoringRestMapper {
    private RuntimeMonitoringRestMapper() {}

    static RuntimeMonitoringController.AcpRuntimeStatusResponse toAcpRuntimeStatusResponse(
            AcpRuntimeStatusSnapshot snapshot, RuntimeMonitoringController.WorkerMeasurement measurement) {
        return new RuntimeMonitoringController.AcpRuntimeStatusResponse(
                snapshot.maxLiveProcesses(),
                snapshot.liveProcesses(),
                snapshot.byAgent(),
                snapshot.processes().stream()
                        .map(process -> new RuntimeMonitoringController.AcpRuntimeProcessResponse(
                                process.runId(),
                                process.codingAgent(),
                                process.command(),
                                process.status()
                        ))
                        .toList(),
                snapshot.assistantLiveProcesses(),
                snapshot.benchmarkLiveSessions(),
                snapshot.configuredThreads(),
                RuntimeMonitoringController.AcpPoolResponse.from(snapshot.pool()),
                measurement
        );
    }

    static RuntimeMonitoringController.WorkspaceCleanupStatusResponse toWorkspaceCleanupStatusResponse(
            List<RunWorkspaceCleanupLogEntity> logEntries,
            DiskSpaceInfo diskSpace,
            RuntimeMonitoringController.WorkerMeasurement measurement
    ) {
        return new RuntimeMonitoringController.WorkspaceCleanupStatusResponse(
                logEntries.stream().map(entry -> toWorkspaceCleanupLogEntryResponse(entry, null)).toList(),
                diskSpace == null ? null : toDiskSpaceResponse(diskSpace),
                measurement
        );
    }

    static RuntimeMonitoringController.WorkspaceCleanupLogEntryResponse toWorkspaceCleanupLogEntryResponse(
            RunWorkspaceCleanupLogEntity entry, String workerId
    ) {
        return new RuntimeMonitoringController.WorkspaceCleanupLogEntryResponse(
                entry.getRunId(),
                entry.getRunStatus().name().toLowerCase(),
                entry.getSizeBytes(),
                entry.getReason().name().toLowerCase(),
                entry.getCleanedAt(),
                entry.getTriggeredBy(),
                workerId
        );
    }

    private static RuntimeMonitoringController.DiskSpaceResponse toDiskSpaceResponse(DiskSpaceInfo diskSpace) {
        return new RuntimeMonitoringController.DiskSpaceResponse(diskSpace.freeBytes(), diskSpace.totalBytes());
    }
}
