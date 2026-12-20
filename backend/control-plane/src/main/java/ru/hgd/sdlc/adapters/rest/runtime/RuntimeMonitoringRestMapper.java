package ru.hgd.sdlc.adapters.rest.runtime;

import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.result.WorkspaceCleanupLogView;
import ru.hgd.sdlc.application.execution.result.WorkspaceCleanupQueueStatus;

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
            List<WorkspaceCleanupLogView> logEntries,
            DiskSpaceInfo diskSpace,
            RuntimeMonitoringController.WorkerMeasurement measurement
    ) {
        return new RuntimeMonitoringController.WorkspaceCleanupStatusResponse(
                logEntries.stream().map(RuntimeMonitoringRestMapper::toWorkspaceCleanupLogEntryResponse).toList(),
                diskSpace == null ? null : toDiskSpaceResponse(diskSpace),
                measurement
        );
    }

    static RuntimeMonitoringController.WorkspaceCleanupLogEntryResponse toWorkspaceCleanupLogEntryResponse(
            WorkspaceCleanupLogView entry
    ) {
        return new RuntimeMonitoringController.WorkspaceCleanupLogEntryResponse(
                entry.runId(),
                entry.runStatus().name().toLowerCase(),
                entry.sizeBytes(),
                entry.reason().toLowerCase(),
                entry.cleanedAt(),
                entry.triggeredBy(),
                entry.workerId()
        );
    }

    static RuntimeMonitoringController.WorkspaceCleanupQueueResponse toWorkspaceCleanupQueueResponse(
            WorkspaceCleanupQueueStatus status) {
        return new RuntimeMonitoringController.WorkspaceCleanupQueueResponse(status.workerId(), status.kind(),
                status.pending(), status.failed(), status.unknownAge(), status.oldestEnqueuedAt(), status.errors());
    }

    private static RuntimeMonitoringController.DiskSpaceResponse toDiskSpaceResponse(DiskSpaceInfo diskSpace) {
        return new RuntimeMonitoringController.DiskSpaceResponse(diskSpace.freeBytes(), diskSpace.totalBytes());
    }
}
