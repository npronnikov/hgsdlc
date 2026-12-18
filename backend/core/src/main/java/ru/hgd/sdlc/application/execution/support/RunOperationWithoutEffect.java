package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Locale;

/**
 * Запрос к запуску, который ответит успехом, но ничего не изменит: отмена, возобновление
 * или повтор публикации уже завершённого запуска. Исход известен службе, а не ответу —
 * она оставляет его в запросе, и журнал записывает такое действие как неудачу.
 */
public final class RunOperationWithoutEffect {

    public static final String ALREADY_FINISHED = "run_already_finished";
    public static final String ALREADY_STOPPING = "run_already_stopping";

    private RunOperationWithoutEffect() {
    }

    /** Отмена: запуск уже останавливается или завершён — запрос ничего не изменит. */
    public static boolean cancelChangesNothing(RunStatus status) {
        return status == RunStatus.STOPPING || finished(status);
    }

    /** Возобновление уже завершённого запуска ничего не изменит. */
    public static boolean resumeChangesNothing(RunStatus status) {
        return finished(status);
    }

    public static void mark(ActivityRequestContextPort requestContext, RunStatus status) {
        if (requestContext == null) {
            return;
        }
        if (status == RunStatus.STOPPING) {
            requestContext.markNoEffect(ALREADY_STOPPING, "Run is already stopping: stopping");
        } else {
            requestContext.markNoEffect(ALREADY_FINISHED, "Run is already finished: "
                    + status.name().toLowerCase(Locale.ROOT));
        }
    }

    private static boolean finished(RunStatus status) {
        return status == RunStatus.COMPLETED || status == RunStatus.FAILED || status == RunStatus.CANCELLED;
    }
}
