package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
@RequiredArgsConstructor
public class PageSkillResolver implements SkillMaterializerPort {

    private static final String SKILLS_PATTERN = "classpath*:assistant/skills/*.md";
    private static final int DESCRIPTION_MAX = 120;

    /** Canonical ordered run-console stems; the single source for both uses below. */
    private static final List<String> RUN_CONSOLE_STEMS = List.of(
            "run", "run-status-triage", "run-node-error-codes", "run-publish-codes", "run-actions-and-symptoms", "flow-debug");

    /** Derived from {@link #RUN_CONSOLE_STEMS} so the materialized set and the hint never drift. */
    public static final Set<String> RUN_SKILL_STEMS = Set.copyOf(RUN_CONSOLE_STEMS);

    // Per-screen stems for the one-line hint; empty = no hint (names only, does not materialize).
    private static final Map<AssistantScreen, List<String>> STEMS_BY_SCREEN = Map.ofEntries(
            Map.entry(AssistantScreen.RUN_CONSOLE, RUN_CONSOLE_STEMS),
            Map.entry(AssistantScreen.RUN_LAUNCH, List.of("run")),
            Map.entry(AssistantScreen.FLOW_DEBUG, List.of(
                    "flow-debug", "flow", "run", "run-status-triage", "run-node-error-codes", "run-actions-and-symptoms")),
            Map.entry(AssistantScreen.HUMAN_GATE, List.of("gate", "run-status-triage", "run-actions-and-symptoms", "app-logs")),
            Map.entry(AssistantScreen.GATES_INBOX, List.of("gate", "run-actions-and-symptoms", "app-logs")),
            Map.entry(AssistantScreen.FLOW_EDITOR, List.of("flow", "flow-yaml", "flow-validation", "proposals")),
            Map.entry(AssistantScreen.FLOWS, List.of("flow", "flow-yaml", "flow-validation", "proposals")),
            Map.entry(AssistantScreen.SKILL_EDITOR, List.of("skill")),
            Map.entry(AssistantScreen.SKILLS, List.of("skill")),
            Map.entry(AssistantScreen.SUBAGENT_EDITOR, List.of("subagent")),
            Map.entry(AssistantScreen.SUBAGENTS, List.of("subagent")),
            Map.entry(AssistantScreen.AUDIT_RUNTIME, List.of("audit", "run-status-triage")),
            Map.entry(AssistantScreen.AUDIT_AGENT, List.of("audit", "run-status-triage")),
            Map.entry(AssistantScreen.AUDIT_REVIEW, List.of("audit")),
            Map.entry(AssistantScreen.ARTIFACTS, List.of("artifacts")),
            Map.entry(AssistantScreen.DELTA_SUMMARY, List.of("delta-summary")),
            Map.entry(AssistantScreen.OVERVIEW, List.of("overview", "run-status-triage")),
            Map.entry(AssistantScreen.PROJECTS, List.of("project")),
            Map.entry(AssistantScreen.PROJECT_SETTINGS, List.of("project")),
            Map.entry(AssistantScreen.AUTONOMY, List.of("project")),
            Map.entry(AssistantScreen.SETTINGS, List.of("settings", "app-logs")),
            Map.entry(AssistantScreen.USERS, List.of("users")),
            Map.entry(AssistantScreen.REQUESTS, List.of("requests")),
            Map.entry(AssistantScreen.BENCHMARK, List.of("benchmark", "benchmark-judge-schema", "benchmark-judge-analysis")),
            Map.entry(AssistantScreen.PRODUCT_PIPELINE, List.of("product-pipeline", "run", "run-publish-codes")),
            Map.entry(AssistantScreen.PROMPT_PACKAGE, List.of("prompt-package")),
            Map.entry(AssistantScreen.SCHEDULE, List.of("schedule")));

    /** Screen-hint stems; never null, empty when no hint. Does NOT materialize. */
    private List<String> screenStems(AssistantScreen screen) {
        if (screen == null) {
            return List.of();
        }
        return STEMS_BY_SCREEN.getOrDefault(screen, List.of());
    }

    // Skills carrying operator-only data (the platform log tail); never materialized or
    // hinted for users without canViewAppLogs — the skill text alone would leak nothing,
    // but promising it to a team member invites fabricated "log readings".
    public static final Set<String> ADMIN_ONLY_STEMS = Set.of("app-logs");

    @Override
    public List<String> stemsForScreen(AssistantScreen screen, boolean includeAdminOnly) {
        List<String> stems = screenStems(screen);
        return includeAdminOnly ? stems : stems.stream().filter(s -> !ADMIN_ONLY_STEMS.contains(s)).toList();
    }

    private final WorkspacePort workspacePort;
    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();

    /** Write {@code <stem>/SKILL.md} per non-underscore skill; log-gated stems NOT included. */
    @Override
    public void materializeInto(Path skillsDir) {
        materialize(skillsDir, null, false);
    }

    /** Materialize only the {@linkplain #ADMIN_ONLY_STEMS log-gated stems} under {@code skillsDir}. */
    @Override
    public void materializeAdminSkillsInto(Path skillsDir) {
        materialize(skillsDir, ADMIN_ONLY_STEMS, true);
    }

    /** Materialize only the {@linkplain #RUN_SKILL_STEMS run-tab stems} under {@code skillsDir}. */
    @Override
    public void materializeRunSkills(Path skillsDir) {
        materialize(skillsDir, RUN_SKILL_STEMS, false);
    }

    // stems == null -> all non-underscore skills; else only matching stems.
    private void materialize(Path skillsDir, Set<String> stems, boolean includeAdminOnly) {
        Resource[] resources;
        try {
            resources = new PathMatchingResourcePatternResolver().getResources(SKILLS_PATTERN);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to enumerate assistant skills on classpath", ex);
        }
        for (Resource resource : resources) {
            String filename = resource.getFilename();
            if (filename == null || !filename.endsWith(".md")) {
                continue;
            }
            String stem = filename.substring(0, filename.length() - ".md".length());
            if (stem.startsWith("_")) {
                continue; // _global is guidance, not a materialized skill
            }
            if (stems != null && !stems.contains(stem)) {
                continue;
            }
            if (!includeAdminOnly && ADMIN_ONLY_STEMS.contains(stem)) {
                continue;
            }
            String body = load(stem);
            if (body == null) {
                continue;
            }
            try {
                Path skillDir = skillsDir.resolve(stem);
                workspacePort.createDirectories(skillDir);
                Path skillFile = skillDir.resolve("SKILL.md");
                workspacePort.writeString(skillFile, synthesize(stem, body), StandardCharsets.UTF_8);
                markReadOnly(skillFile);
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to materialize assistant skill: " + stem, ex);
            }
        }
    }

    /** Cached {@code _global.md} body, or empty if missing. */
    @Override
    public Optional<String> globalGuidance() {
        return Optional.ofNullable(load("_global"));
    }

    private String synthesize(String stem, String body) {
        if (body.startsWith("---")) {
            return body;
        }
        return "---\nname: " + stem + "\ndescription: \"" + deriveDescription(body, stem) + "\"\n---\n" + body;
    }

    // First "Назначение:" line else first non-heading line; newlines→space, quotes→single, capped, fallback stem.
    private String deriveDescription(String body, String stem) {
        String[] lines = body.split("\n", -1);
        String picked = null;
        for (String raw : lines) {
            if (raw.contains("Назначение:")) {
                int colon = raw.indexOf(':');
                picked = colon >= 0 ? raw.substring(colon + 1).trim() : "";
                break;
            }
        }
        if (picked == null) {
            for (String raw : lines) {
                String line = raw.trim();
                if (!line.isEmpty() && !line.startsWith("#")) {
                    picked = line;
                    break;
                }
            }
        }
        if (picked == null || picked.isEmpty()) {
            return stem;
        }
        String desc = picked.replace("\n", " ").replace("\r", " ").replace("\"", "'");
        if (desc.length() > DESCRIPTION_MAX) {
            desc = desc.substring(0, DESCRIPTION_MAX);
        }
        return desc.isEmpty() ? stem : desc;
    }

    private void markReadOnly(Path skillFile) {
        try {
            Files.setPosixFilePermissions(skillFile, PosixFilePermissions.fromString("r--r--r--"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // best-effort: non-POSIX FS has no permission model to set
        }
    }

    private String load(String name) {
        String cached = cache.get(name);
        if (cached != null) {
            return cached;
        }
        try {
            ClassPathResource resource = new ClassPathResource("assistant/skills/" + name + ".md");
            if (!resource.exists()) {
                return null; // not cached: recompute on next call
            }
            String content = resource.getContentAsString(StandardCharsets.UTF_8);
            cache.put(name, content); // cache successful loads only
            return content;
        } catch (IOException ex) {
            return null;
        }
    }
}
