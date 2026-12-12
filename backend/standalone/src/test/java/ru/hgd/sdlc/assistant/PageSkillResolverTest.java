package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives the real classpath skills through the materializer API
 * ({@link PageSkillResolver#materializeInto},
 * {@link PageSkillResolver#materializeRunSkills},
 * {@link PageSkillResolver#globalGuidance}) using the production
 * {@link DefaultWorkspaceAdapter} (a {@link WorkspacePort} over
 * {@link java.nio.file.Files}) against a throwaway temp dir.
 *
 * <p>Pins three invariants:
 * <ul>
 *   <li>{@code _global.md} guidance is exposed separately and is non-empty;</li>
 *   <li>{@code materializeInto} writes one frontmatter {@code <stem>/SKILL.md}
 *       per non-underscore skill except the {@link PageSkillResolver#ADMIN_ONLY_STEMS}
 *       (and never for {@code _global}/{@code _default});</li>
 *   <li>{@code materializeRunSkills} writes exactly the six
 *       {@link PageSkillResolver#RUN_SKILL_STEMS} subdirs and nothing else.</li>
 * </ul>
 */
class PageSkillResolverTest {

    /** NON-underscore {@code .md} skills minus the one admin-only stem (app-logs). */
    private static final int EXPECTED_COMMON_SKILL_COUNT = 27;

    private static final Set<String> RUN_STEMS = Set.of(
            "run", "run-status-triage", "run-node-error-codes",
            "run-publish-codes", "run-actions-and-symptoms", "flow-debug");

    private final WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
    private final PageSkillResolver resolver = new PageSkillResolver(workspacePort);

    @Test
    void benchmarkHintsAllThreeSkills() {
        assertEquals(List.of("benchmark", "benchmark-judge-schema", "benchmark-judge-analysis"),
                resolver.stemsForScreen(AssistantScreen.BENCHMARK, false));
    }

    @Test
    void benchmarkSchemaExamplesValidateWithCurrentServerContract() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var defaults = new ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults(mapper);
        String skill = new String(getClass().getResourceAsStream("/assistant/skills/benchmark-judge-schema.md").readAllBytes(), StandardCharsets.UTF_8);
        var examples = java.util.regex.Pattern.compile("```json\\s*(.*?)```", java.util.regex.Pattern.DOTALL).matcher(skill);
        int count = 0;
        while (examples.find()) {
            var merged = mapper.readTree(defaults.schema(examples.group(1)));
            assertTrue(merged.path("properties").has("challenger"));
            assertTrue(merged.path("$defs").path("result").path("properties").size() > 8);
            count++;
        }
        assertEquals(2, count);
    }

    @Test
    void globalGuidanceReturnsGlobalBody() {
        Optional<String> guidance = resolver.globalGuidance();
        assertTrue(guidance.isPresent(), "_global.md must be on the classpath");
        assertFalse(guidance.get().isBlank(), "_global.md body must be non-empty");
    }

    @Test
    void stemsForRunConsoleAreTheRunSkillSubset() {
        List<String> stems = resolver.stemsForScreen(AssistantScreen.RUN_CONSOLE, false);
        assertEquals(RUN_STEMS, Set.copyOf(stems),
                "RUN_CONSOLE must hint exactly the six run stems, got " + stems);
    }

    @Test
    void stemsForScreenWithoutDedicatedSkillIsEmpty() {
        assertTrue(resolver.stemsForScreen(AssistantScreen.UNKNOWN, false).isEmpty(),
                "UNKNOWN has no dedicated skill -> empty hint");
        assertTrue(resolver.stemsForScreen(null, false).isEmpty(),
                "null screen -> empty hint");
    }

    @Test
    void stemsForScreenOnlyNamesExistingSkillFiles() throws IOException {
        // Every hinted stem must correspond to a real non-underscore skill file,
        // so the hint never names a skill the agent cannot read. Materialize the
        // full catalog once and read the produced subdirs as the available set.
        Set<String> available;
        Path tmp = Files.createTempDirectory("page-skill-stems-check");
        try {
            resolver.materializeInto(tmp);
            resolver.materializeAdminSkillsInto(tmp);
            try (Stream<Path> children = Files.list(tmp)) {
                available = children.filter(Files::isDirectory)
                        .map(p -> p.getFileName().toString())
                        .collect(Collectors.toSet());
            }
        } finally {
            deleteRecursively(tmp);
        }
        for (AssistantScreen screen : AssistantScreen.values()) {
            // с флагом true проверяем ВСЕ стемы подсказок, включая админские
            for (String stem : resolver.stemsForScreen(screen, true)) {
                assertTrue(available.contains(stem),
                        "hinted stem " + stem + " for " + screen + " has no skill file, available=" + available);
            }
        }
    }

    @Test
    void materializeIntoCreatesOneFrontmatterSkillPerNonUnderscoreFile() throws IOException {
        Path tmp = Files.createTempDirectory("page-skill-resolver-test");
        try {
            resolver.materializeInto(tmp);

            Set<String> materialized;
            try (Stream<Path> children = Files.list(tmp)) {
                materialized = children.filter(Files::isDirectory)
                        .map(p -> p.getFileName().toString())
                        .collect(Collectors.toSet());
            }
            assertEquals(EXPECTED_COMMON_SKILL_COUNT, materialized.size(),
                    "one subdir per non-underscore non-admin skill, got " + materialized);

            for (String stem : materialized) {
                assertSkillFileHasFrontmatter(tmp.resolve(stem), stem);
            }

            assertFalse(materialized.contains("_global"),
                    "_global must not be materialized as a skill subdir");
            assertFalse(materialized.contains("_default"),
                    "_default must not be materialized as a skill subdir");
        } finally {
            deleteRecursively(tmp);
        }
    }

    @Test
    void materializeRunSkillsCreatesExactlyTheRunSubset() throws IOException {
        assertEquals(RUN_STEMS, PageSkillResolver.RUN_SKILL_STEMS,
                "RUN_SKILL_STEMS must be exactly the six run stems");

        Path tmp = Files.createTempDirectory("page-skill-resolver-test");
        try {
            resolver.materializeRunSkills(tmp);

            Set<String> materialized;
            try (Stream<Path> children = Files.list(tmp)) {
                materialized = children.filter(Files::isDirectory)
                        .map(p -> p.getFileName().toString())
                        .collect(Collectors.toSet());
            }
            assertEquals(RUN_STEMS, materialized,
                    "materializeRunSkills must materialize exactly the 6 run stems, got " + materialized);
            assertEquals(6, materialized.size(),
                    "run subset size must be exactly 6, got " + materialized.size());

            for (String stem : RUN_STEMS) {
                assertSkillFileHasFrontmatter(tmp.resolve(stem), stem);
            }
        } finally {
            deleteRecursively(tmp);
        }
    }

    @Test
    void stemsForScreenFiltersAdminOnlyStemsByFlag() {
        // SETTINGS hints settings + app-logs for an admin, settings only for everyone else.
        assertEquals(List.of("settings", "app-logs"), resolver.stemsForScreen(AssistantScreen.SETTINGS, true));
        assertEquals(List.of("settings"), resolver.stemsForScreen(AssistantScreen.SETTINGS, false));
        assertTrue(resolver.stemsForScreen(AssistantScreen.UNKNOWN, false).isEmpty());
    }

    @Test
    void adminOnlySkillsMaterializeOnlyThroughTheAdminCall() throws IOException {
        // Skill files are materialized read-only, so each run needs its own dir.
        Path common = Files.createTempDirectory("page-skill-admin-split");
        Path admin = Files.createTempDirectory("page-skill-admin-split-admin");
        try {
            resolver.materializeInto(common);
            try (Stream<Path> children = Files.list(common)) {
                for (Path child : children.toList()) {
                    assertNotEquals("app-logs", child.getFileName().toString(),
                            "admin-only skill must not land in the common session set");
                }
            }
            resolver.materializeAdminSkillsInto(admin);
            assertTrue(Files.isDirectory(admin.resolve("app-logs")),
                    "the admin call must materialize the app-logs skill");
        } finally {
            deleteRecursively(common);
            deleteRecursively(admin);
        }
    }

    private static void assertSkillFileHasFrontmatter(Path dir, String stem) throws IOException {
        Path skillFile = dir.resolve("SKILL.md");
        assertTrue(Files.isRegularFile(skillFile), "SKILL.md missing for skill " + stem);

        String content = Files.readString(skillFile, StandardCharsets.UTF_8);
        String[] lines = content.split("\n", -1);
        assertEquals("---", lines[0], "first line must open frontmatter for " + stem);

        String nameLine = null;
        String descLine = null;
        for (String line : lines) {
            if (nameLine == null && line.startsWith("name:")) {
                nameLine = line.substring("name:".length()).trim();
            }
            if (descLine == null && line.startsWith("description:")) {
                descLine = line.substring("description:".length()).trim();
            }
        }
        assertEquals(stem, nameLine, "frontmatter name must equal stem for " + stem);
        assertTrue(descLine != null && descLine.length() >= 2
                        && descLine.startsWith("\"") && descLine.endsWith("\""),
                "description must be a quoted value for " + stem + ": " + descLine);
        String inner = descLine.substring(1, descLine.length() - 1);
        assertFalse(inner.isBlank(), "description must be non-empty for " + stem);
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best-effort cleanup of the temp dir (skills are written read-only)
                }
            });
        }
    }
}
