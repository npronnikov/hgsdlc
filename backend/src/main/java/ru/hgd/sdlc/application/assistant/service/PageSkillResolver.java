package ru.hgd.sdlc.application.assistant.service;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Materializes the trusted static Markdown skills living on the classpath
 * ({@code assistant/skills/*.md}) into a runtime workspace as one
 * {@code <stem>/SKILL.md} per skill — the on-disk shape the coding agent reads.
 *
 * <p>Files whose basename starts with {@code _} (e.g. {@code _global.md})
 * are guidance, not skills, and are NEVER materialized.
 * {@link #globalGuidance()} exposes {@code _global.md} separately for inline
 * prompt composition.
 *
 * <p>Each {@code SKILL.md} gets synthesized YAML frontmatter ({@code name},
 * {@code description}) prepended — unless the body already opens with
 * {@code ---}, in which case it is written verbatim. The description is derived
 * from the first {@code Назначение:} line (or the first non-heading line) and is
 * never empty. Files are written read-only ({@code r--r--r--}) best-effort so a
 * coding agent cannot mutate its own skills.
 *
 * <p>Bodies are cached by stem in a {@link ConcurrentHashMap} so repeated
 * {@link #materializeInto} calls do not re-read the classpath. Follows the
 * {@code ProjectRulesTemplateService} precedent: application layer loading
 * Markdown via spring-core {@code ClassPathResource} (ArchUnit allows it).
 */
@Component
public class PageSkillResolver {

    private static final String SKILLS_PATTERN = "classpath*:assistant/skills/*.md";
    private static final int DESCRIPTION_MAX = 120;

    /**
     * Stems materialized for the run-tab assistant context (the run skill plus
     * the four run-scoped troubleshooting skills). {@code null} stems means all
     * non-underscore skills; this set narrows to just these five.
     */
    public static final Set<String> RUN_SKILL_STEMS =
            Set.of("run", "run-status-triage", "run-node-error-codes", "run-publish-codes", "run-actions-and-symptoms");

    private final WorkspacePort workspacePort;
    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();

    public PageSkillResolver(WorkspacePort workspacePort) {
        this.workspacePort = workspacePort;
    }

    /**
     * Write one {@code <stem>/SKILL.md} per non-underscore skill under
     * {@code skillsDir}, with synthesized frontmatter. Underscore-prefixed
     * files ({@code _global}) are skipped.
     */
    public void materializeInto(Path skillsDir) {
        materialize(skillsDir, null);
    }

    /**
     * Write one {@code <stem>/SKILL.md} for each of the
     * {@linkplain #RUN_SKILL_STEMS run-tab skill stems} under {@code skillsDir},
     * with the same synthesized frontmatter and read-only handling as
     * {@link #materializeInto(Path)}.
     */
    public void materializeRunSkills(Path skillsDir) {
        materialize(skillsDir, RUN_SKILL_STEMS);
    }

    /**
     * Shared materialization. {@code stems == null} means all non-underscore
     * skills; otherwise only those whose stem is in {@code stems} (still
     * skipping {@code _}-prefixed guidance files).
     */
    private void materialize(Path skillsDir, Set<String> stems) {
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

    /**
     * The {@code _global.md} body (cached), or empty if the classpath resource
     * is missing. Used to inline global rules into the assistant prompt.
     */
    public Optional<String> globalGuidance() {
        return Optional.ofNullable(load("_global"));
    }

    private String synthesize(String stem, String body) {
        if (body.startsWith("---")) {
            return body;
        }
        return "---\nname: " + stem + "\ndescription: \"" + deriveDescription(body, stem) + "\"\n---\n" + body;
    }

    /**
     * First line containing {@code Назначение:} → text after its first colon;
     * else the first non-empty non-heading line. Newlines flattened to spaces,
     * double quotes escaped to single, truncated to {@value DESCRIPTION_MAX}
     * chars. Falls back to {@code stem} if somehow empty.
     */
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
