package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Скил app-logs (срез лога платформы в воркспейсе ассистента):
 * <ul>
 *   <li>стем присутствует в админской подсказке экранов SETTINGS / HUMAN_GATE /
 *       GATES_INBOX и отфильтровывается из не-админской;</li>
 *   <li>стем ОТСУТСТВУЕТ в {@link PageSkillResolver#RUN_SKILL_STEMS} и в подсказке
 *       RUN_CONSOLE — иначе скил утянется в run-воркспейсы, где снапшота лога нет;</li>
 *   <li>файл материализуется ТОЛЬКО admin-вызовом materializeAdminSkillsInto
 *       (обычный materializeInto его не пишет), с нашим frontmatter.</li>
 * </ul>
 */
class PageSkillResolverAppLogsTest {

    private final PageSkillResolver resolver = new PageSkillResolver(new DefaultWorkspaceAdapter());

    @Test
    void appLogsStemHintedOnSettingsAndGateScreensForAdminOnly() {
        for (AssistantScreen screen : new AssistantScreen[]{
                AssistantScreen.SETTINGS, AssistantScreen.HUMAN_GATE, AssistantScreen.GATES_INBOX}) {
            assertTrue(resolver.stemsForScreen(screen, true).contains("app-logs"),
                    screen + " must hint the app-logs skill to an admin");
            assertFalse(resolver.stemsForScreen(screen, false).contains("app-logs"),
                    screen + " must not hint the app-logs skill to a non-admin");
        }
    }

    @Test
    void appLogsStemNeverReachesRunSkillStemsOrRunConsoleHint() {
        assertFalse(PageSkillResolver.RUN_SKILL_STEMS.contains("app-logs"),
                "run workspaces have no log snapshot; the skill must not leak there");
        assertFalse(resolver.stemsForScreen(AssistantScreen.RUN_CONSOLE, true).contains("app-logs"),
                "RUN_CONSOLE hint mirrors RUN_CONSOLE_STEMS and must stay without app-logs");
    }

    @Test
    void appLogsSkillMaterializesOnlyThroughAdminCall(@TempDir Path workspace) {
        resolver.materializeAdminSkillsInto(workspace);

        Path skill = workspace.resolve("app-logs").resolve("SKILL.md");
        assertTrue(Files.exists(skill), "app-logs/SKILL.md must land in the assistant workspace");
        try (var reader = Files.newBufferedReader(skill)) {
            String frontmatter = reader.readLine() + "\n" + reader.readLine();
            assertTrue(frontmatter.contains("name: app-logs"),
                    "materialized skill keeps its frontmatter, first lines: " + frontmatter);
        } catch (Exception ex) {
            throw new AssertionError("Failed to read materialized app-logs skill", ex);
        }
    }
}
