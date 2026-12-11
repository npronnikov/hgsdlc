package ru.hgd.sdlc.application.settings;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.Optional;

@Service
@RequiredArgsConstructor
public class ExecutionSettingsRevisions implements ExecutionSettingsSnapshotReader {
    private final SystemSettingStore settings;
    private final RuntimeSettingsAssembler assembler;

    @Override
    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<ExecutionSettingsSnapshot> readAfter(long appliedRevision) {
        long revision = settings.findExecutionRevision()
                .orElseThrow(() -> new IllegalStateException("Execution settings revision is unavailable"));
        if (revision <= appliedRevision) {
            return Optional.empty();
        }
        try {
            var values = assembler.getRuntimeSettings();
            var profiles = settings.findSetting(SystemSettingStore.EXECUTION_PROFILES_KEY)
                    .map(SystemSetting::getSettingValue).orElse(null);
            var limits = new AcpCapacityLimits(values.acpMaxLiveProcesses(), values.assistantMaxSessions(),
                    values.benchmarkMaxSessions());
            return Optional.of(new ExecutionSettingsSnapshot(revision, limits, profiles));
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
