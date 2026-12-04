package ru.hgd.sdlc.application.execution.support;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Shared coding-agent facts for BOTH agent paths (run ACP process + assistant session):
// one list of supported agents, one settings-file layout, and one catalog of agent data
// directories, so the paths cannot drift.
public final class CodingAgents {

    public static final Set<String> SUPPORTED = Set.of("claude", "qwen", "gigacode", "codex", "opencode");

    private CodingAgents() {}

    /** Где лежит каталог данных агента относительно точки отсчёта. */
    public enum DataScope {
        /** Прямой потомок корня workspace рана (например {@code <runRoot>/.qwen}). */
        RUN_ROOT,
        /** Корень данных в домашнем каталоге сервера (например {@code ~/.qwen/projects}). */
        HOME
    }

    /**
     * Каталог данных кодинг-агента. Для {@link DataScope#RUN_ROOT} — имя подкаталога
     * относительно корня рана. Для {@link DataScope#HOME} — путь относительно домашнего
     * каталога сервера; конкретные записи, привязанные к рану, вычисляются потребителем.
     */
    public record AgentDataDir(String relativeDir, DataScope scope) {}

    // RUN_ROOT-каталоги данных подтверждены кодом платформы (см. research.md §1): папки
    // агента в ране (.qwen/.claude/.gigacode/.opencode — их резервирует RepositoryAlias и
    // исключает из git RunWorkspaceBootstrap) и .codex-home для codex (CODEX_HOME ставит
    // AcpProcessLauncher). При зачистке рана они уже удаляются как прямые потомки; список
    // фиксирует их явно как единый источник истины (FR-002).
    //
    // HOME-каталоги (projects/sessions/history в ~/.<agent>) НЕ зафиксированы: их перечень
    // и правила именования привязанных к рану записей требует эмпирической верификации
    // layout (задача R1, открытый вопрос Q1). До верификации HOME-часть пуста — fail-closed:
    // ничего привязанного не объявляем, ничего лишнего не удаляем.
    private static final Map<String, List<AgentDataDir>> DATA_DIRS = Map.of(
            "claude", List.of(new AgentDataDir(".claude", DataScope.RUN_ROOT)),
            "qwen", List.of(new AgentDataDir(".qwen", DataScope.RUN_ROOT)),
            "gigacode", List.of(new AgentDataDir(".gigacode", DataScope.RUN_ROOT)),
            "codex", List.of(new AgentDataDir(".codex-home", DataScope.RUN_ROOT)),
            "opencode", List.of(new AgentDataDir(".opencode", DataScope.RUN_ROOT))
    );

    public static boolean isSupported(String agent) {
        return agent != null && SUPPORTED.contains(agent);
    }

    public static Path agentSettingsPath(Path root, String agent) {
        if ("opencode".equals(agent)) {
            return root.resolve("opencode.json");
        }
        return root.resolve("." + agent).resolve("settings.json");
    }

    /**
     * Единый источник истины по каталогам данных агента (FR-001). Для неподдерживаемого
     * агента возвращает пустой список (fail-closed).
     */
    public static List<AgentDataDir> agentDataDirs(String agent) {
        if (agent == null) {
            return List.of();
        }
        return DATA_DIRS.getOrDefault(agent, List.of());
    }

    /** Каталоги данных внутри корня рана (прямые потомки runRoot). */
    public static List<AgentDataDir> runRootDataDirs(String agent) {
        return agentDataDirs(agent).stream().filter(dir -> dir.scope() == DataScope.RUN_ROOT).toList();
    }

    /** Корни данных в домашнем каталоге сервера. Пусто до верификации layout (R1/Q1). */
    public static List<AgentDataDir> homeDataDirs(String agent) {
        return agentDataDirs(agent).stream().filter(dir -> dir.scope() == DataScope.HOME).toList();
    }
}
