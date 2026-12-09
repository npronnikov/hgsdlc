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
public class ExecutionSettingsRevisions {
    private final SystemSettingStore settings;
    private final RuntimeSettingsAssembler assembler;

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<ExecutionSettingsSnapshot> readAfter(long appliedRevision) {
        long revision = settings.findSetting(SystemSettingStore.SETTINGS_REVISION_KEY)
                .map(ExecutionSettingsRevisions::parse)
                .orElseThrow(() -> new IllegalStateException("Execution settings revision is unavailable"));
        if (revision <= appliedRevision) {
            return Optional.empty();
        }
        try {
            var values = assembler.getRuntimeSettings();
            var profiles = settings.findSetting(SystemSettingStore.EXECUTION_PROFILES_KEY)
                    .map(SystemSetting::getSettingValue).orElse(null);
            return Optional.of(new ExecutionSettingsSnapshot(revision, values, profiles));
        } catch (RuntimeException failure) {
            throw new UnreadableSnapshot(revision, failure);
        }
    }

    public static final class UnreadableSnapshot extends RuntimeException {
        private final long revision;

        private UnreadableSnapshot(long revision, RuntimeException cause) {
            super("Execution settings snapshot could not be read", cause);
            this.revision = revision;
        }

        public long revision() {
            return revision;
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
