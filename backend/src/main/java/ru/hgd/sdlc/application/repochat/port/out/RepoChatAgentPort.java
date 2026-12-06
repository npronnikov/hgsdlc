package ru.hgd.sdlc.application.repochat.port.out;

import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.domain.repochat.RepoChatMode;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * Живые ACP-сессии чатов по репозиторию. Процесс агента запускается в песочнице чата по
 * правилам AI-ноды (launch-команда и agent settings JSON рантайма, контроль путей ACP).
 */
public interface RepoChatAgentPort {

    /**
     * Выполняет ход в сессии чата, поднимая её при необходимости.
     *
     * @param sandboxRoot корень песочницы чата: граница файлового канала ACP
     * @param repoRoot рабочая копия: cwd ACP-сессии
     * @param history промпт-префикс с недавней историей; применяется только к свежей сессии
     * @return stop reason агента
     */
    String prompt(UUID chatId, Path sandboxRoot, Path repoRoot, String message, String history,
                  RepoChatMode mode, String model, AcpTurnListener listener);

    /** Прерывает активный ход чата, если он есть. */
    void cancel(UUID chatId);

    /** Останавливает процесс агента чата и освобождает слот. */
    void evict(UUID chatId);

    /** Каталог моделей кодинг-агента рантайма (для селектора до первой сессии). */
    AssistantChatModels modelCatalog();

    /**
     * Пути agent settings JSON всех поддерживаемых агентов относительно рабочей копии: исключаются
     * из изменений и патча независимо от того, какой агент выбран в рантайме сейчас.
     */
    List<String> agentSettingsRelativePaths();
}
