package ru.hgd.sdlc.application.settings;

import java.time.Instant;
import java.util.List;

public record CatalogRepairResult(
        String status,
        String message,
        Instant startedAt,
        Instant finishedAt,
        String mode,
        String requestedBy,
        int scannedSkills,
        int scannedSubagents,
        int scannedFlows,
        int inserted,
        int updated,
        int skipped,
        List<RepairError> errors
) {
    public static CatalogRepairResult failed(
            String message,
            Instant startedAt,
            Instant finishedAt,
            String requestedBy,
            List<RepairError> errors,
            CatalogRepairMode mode
    ) {
        return new CatalogRepairResult(
                "failed", message, startedAt, finishedAt, mode.apiValue(), requestedBy,
                0, 0, 0, 0, 0, 0,
                errors == null ? List.of() : List.copyOf(errors)
        );
    }

    public static CatalogRepairResult running(
            String message,
            Instant startedAt,
            String requestedBy,
            CatalogRepairMode mode
    ) {
        return new CatalogRepairResult(
                "running", message, startedAt, startedAt, mode.apiValue(), requestedBy,
                0, 0, 0, 0, 0, 0, List.of()
        );
    }

    public record RepairError(String path, String message) {}
}
