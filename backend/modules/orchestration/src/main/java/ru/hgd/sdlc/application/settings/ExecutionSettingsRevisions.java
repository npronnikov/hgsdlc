package ru.hgd.sdlc.application.settings;

import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.Optional;
import java.util.function.Supplier;

public class ExecutionSettingsRevisions implements ExecutionSettingsSnapshotReader {
    private final WorkerSettingQueries settings;
    private final Supplier<AcpCapacityLimits> capacitySnapshot;

    public ExecutionSettingsRevisions(WorkerSettingQueries settings) {
        this(settings, () -> AcpCapacityLimits.fromSettings(settings.findAll()));
    }

    public ExecutionSettingsRevisions(WorkerSettingQueries settings, Supplier<AcpCapacityLimits> capacitySnapshot) {
        this.settings = settings;
        this.capacitySnapshot = capacitySnapshot;
    }

    @Override
    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<ExecutionSettingsSnapshot> readAfter(long appliedRevision) {
        long revision = settings.findById(WorkerExecutionSettings.REVISION_KEY)
                .map(ExecutionSettingsRevisions::parse)
                .orElseThrow(() -> new IllegalStateException("Execution settings revision is unavailable"));
        if (revision <= appliedRevision) {
            return Optional.empty();
        }
        try {
            var limits = capacitySnapshot.get();
            return Optional.of(new ExecutionSettingsSnapshot(revision, limits));
        } catch (RuntimeException failure) {
            throw new UnreadableSnapshot(revision, failure);
        }
    }

    static long parse(SystemSetting setting) {
        try {
            long revision = Long.parseLong(setting.getSettingValue());
            if (revision >= 0) {
                return revision;
            }
        } catch (NumberFormatException ignored) {
            // Diagnostics do not include persisted setting contents.
        }
        throw new IllegalStateException("Execution settings revision is invalid");
    }
}
