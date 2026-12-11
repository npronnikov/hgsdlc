package ru.hgd.sdlc.domain.execution;

import java.util.List;

public enum RunStatus {
    CREATED,
    RUNNING,
    QUEUED,
    WAITING_GATE,
    HUMAN_TAKEOVER,
    WAITING_PUBLISH,
    PUBLISH_FAILED,
    AWAITING_MERGE,
    // Ран припаркован на узле external_gate: ждёт терминального результата
    // внешней системы (polling или callback); work-ветки живые, ран активен
    WAITING_EXTERNAL_GATE,
    STOPPING,
    CRASHED,
    COMPLETED,
    FAILED,
    CANCELLED;

    private static final List<RunStatus> ACTIVE_STATUSES = List.of(
            CREATED,
            RUNNING,
            QUEUED,
            WAITING_GATE,
            HUMAN_TAKEOVER,
            WAITING_PUBLISH,
            PUBLISH_FAILED,
            // PR-группа открыта, ждёт ручного мёрджа в SCM-хосте: work-ветки ещё «живые»,
            // поэтому ран активен и блокирует параллельные запуски/оверлап расписаний
            AWAITING_MERGE,
            WAITING_EXTERNAL_GATE,
            STOPPING
    );
    private static final List<RunStatus> TERMINAL_STATUSES = List.of(
            COMPLETED,
            FAILED,
            CANCELLED,
            CRASHED
    );
    private static final List<RunStatus> RESTART_RECOVERY_STATUSES = List.of(
            CREATED,
            RUNNING,
            QUEUED,
            WAITING_GATE,
            HUMAN_TAKEOVER,
            WAITING_PUBLISH
    );
    private static final List<RunStatus> GATE_WAIT_STATUSES = List.of(
            WAITING_GATE,
            HUMAN_TAKEOVER,
            // AcpProcessSweeper подвешивает простаивающего агента и на ожидании
            // внешнего гейта — ран вернётся в тот же процесс после резолюции
            WAITING_EXTERNAL_GATE
    );
    private static final List<RunStatus> WORKSPACE_BUSY_STATUSES = List.of(
            RUNNING,
            QUEUED,
            STOPPING
    );
    private static final List<RunStatus> FAILED_STATUSES = List.of(
            FAILED,
            PUBLISH_FAILED
    );
    // PUBLISH_FAILED сюда не входит: работа рана завершена, публикация ждёт повтора,
    // поэтому такой ран не удерживает следующее окно расписания
    private static final List<RunStatus> SCHEDULE_OVERLAP_BLOCKING_STATUSES = List.of(
            CREATED,
            RUNNING,
            QUEUED,
            WAITING_GATE,
            HUMAN_TAKEOVER,
            WAITING_PUBLISH,
            AWAITING_MERGE,
            WAITING_EXTERNAL_GATE,
            STOPPING
    );

    public static List<RunStatus> activeStatuses() {
        return ACTIVE_STATUSES;
    }

    public static List<RunStatus> terminalStatuses() {
        return TERMINAL_STATUSES;
    }

    public static List<RunStatus> parallelBlockingStatuses() {
        return ACTIVE_STATUSES;
    }

    public static List<RunStatus> parallelBlockingStatuses(RunLaunchSource launchSource) {
        return launchSource == RunLaunchSource.SCHEDULE ? SCHEDULE_OVERLAP_BLOCKING_STATUSES : ACTIVE_STATUSES;
    }

    public static List<RunStatus> scheduleOverlapBlockingStatuses() {
        return SCHEDULE_OVERLAP_BLOCKING_STATUSES;
    }

    public static List<RunStatus> restartRecoveryStatuses() {
        return RESTART_RECOVERY_STATUSES;
    }

    public static List<RunStatus> gateWaitStatuses() {
        return GATE_WAIT_STATUSES;
    }

    public static List<RunStatus> workspaceBusyStatuses() {
        return WORKSPACE_BUSY_STATUSES;
    }

    public static List<RunStatus> failedStatuses() {
        return FAILED_STATUSES;
    }

    public boolean isActive() {
        return ACTIVE_STATUSES.contains(this);
    }

    public boolean isStoppingOrCancelled() {
        return this == STOPPING || this == CANCELLED;
    }

    public boolean isTerminal() {
        return TERMINAL_STATUSES.contains(this);
    }

    public boolean blocksWorkspaceEdit() {
        return WORKSPACE_BUSY_STATUSES.contains(this);
    }
}
