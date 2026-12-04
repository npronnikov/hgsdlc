package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// FR-001: единый источник истины по каталогам данных агента не должен «расъезжаться»
// со списком SUPPORTED; неизвестный агент — пустой перечень (fail-closed).
class CodingAgentsTest {

    @Test
    void everySupportedAgentHasRunRootDataDirs() {
        for (String agent : CodingAgents.SUPPORTED) {
            List<CodingAgents.AgentDataDir> runRoot = CodingAgents.runRootDataDirs(agent);
            assertFalse(runRoot.isEmpty(), "RUN_ROOT data dirs must be declared for " + agent);
            assertTrue(runRoot.stream().allMatch(dir -> dir.scope() == CodingAgents.DataScope.RUN_ROOT));
            assertTrue(runRoot.stream().allMatch(dir -> !dir.relativeDir().isBlank()));
        }
    }

    @Test
    void codexRunRootDataDirIsCodexHome() {
        List<String> codexDirs = CodingAgents.runRootDataDirs("codex").stream()
                .map(CodingAgents.AgentDataDir::relativeDir)
                .toList();
        assertTrue(codexDirs.contains(".codex-home"),
                "codex data lives in .codex-home (CODEX_HOME set by AcpProcessLauncher)");
    }

    @Test
    void unknownAgentYieldsEmptyCatalogFailClosed() {
        assertTrue(CodingAgents.agentDataDirs("unknown-agent").isEmpty());
        assertTrue(CodingAgents.runRootDataDirs("unknown-agent").isEmpty());
        assertTrue(CodingAgents.homeDataDirs("unknown-agent").isEmpty());
        assertTrue(CodingAgents.agentDataDirs(null).isEmpty());
    }

    @Test
    void homeCatalogIsEmptyUntilLayoutVerified() {
        // HOME-часть заполняется только после эмпирической верификации layout (R1/Q1).
        // До верификации она обязана быть пустой — fail-closed: ничего привязанного не удаляем.
        for (String agent : CodingAgents.SUPPORTED) {
            assertTrue(CodingAgents.homeDataDirs(agent).isEmpty(),
                    "HOME data dirs must stay empty until R1 verifies the layout for " + agent);
        }
    }

    @Test
    void catalogIsDeterministicAcrossCalls() {
        for (String agent : CodingAgents.SUPPORTED) {
            assertEquals(CodingAgents.agentDataDirs(agent), CodingAgents.agentDataDirs(agent));
        }
    }

    @Test
    void settingsLayoutStaysConsistentWithDataDirs() {
        // settings-путь агента лежит внутри его RUN_ROOT-каталога данных (кроме opencode.json).
        Path root = Path.of("/run");
        assertEquals(root.resolve(".qwen").resolve("settings.json"), CodingAgents.agentSettingsPath(root, "qwen"));
        assertEquals(root.resolve("opencode.json"), CodingAgents.agentSettingsPath(root, "opencode"));
    }
}
