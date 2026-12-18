package ru.hgd.sdlc.application.settings;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.application.settings.port.out.SettingsCommands;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Instant;

@Component
public class SettingsWriteOperations {
    private final WorkerSettingQueries repository;
    private final SettingsCommands commands;
    private final ApplicationEventPublisher eventPublisher;

    public SettingsWriteOperations(WorkerSettingQueries repository, SettingsCommands commands, ApplicationEventPublisher eventPublisher) {
        this.repository = repository;
        this.commands = commands;
        this.eventPublisher = eventPublisher;
    }

    public SystemSetting upsert(String key, String value, String actorId) {
        String normalizedValue = value == null ? "" : value;
        SystemSetting setting = repository.findById(key).orElse(null);
        // частичный PUT с null=keep резолвит и перезаписывает все ключи разом —
        // не трогаем updated_at/by настроек, чьё значение не изменилось
        if (setting != null && normalizedValue.equals(setting.getSettingValue())) {
            return setting;
        }
        if (setting == null) {
            setting = SystemSetting.builder().settingKey(key).build();
        }
        setting.setSettingValue(normalizedValue);
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return commands.save(setting);
    }

    /** Serializes settings writes with catalog publication admission until their transaction commits. */
    public SystemSetting lockExecutionRevision() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            return null;
        }
        return commands.lockById(WorkerExecutionSettings.REVISION_KEY)
                .orElseThrow(() -> new IllegalStateException("Execution settings revision is unavailable"));
    }

    public void advanceExecutionRevision(SystemSetting revision, String actorId) {
        if (revision == null) {
            return;
        }
        long next = Math.incrementExact(ExecutionSettingsRevisions.parse(revision));
        revision.setSettingValue(Long.toString(next));
        revision.setUpdatedAt(Instant.now());
        revision.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        commands.save(revision);
        eventPublisher.publishEvent(new ExecutionSettingsChangedEvent());
    }
}
