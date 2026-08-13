package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drift canary (#17): pins the assistant skill docs ({@code
 * resources/assistant/skills/*.md}) against the Java {@code enum} classes when
 * a skill explicitly claims to list the <em>full</em> enum. Skills use the
 * Russian marker {@code "полный enum `X`"} (or {@code "полный `X = a|b|c`"})
 * to assert completeness; once a skill pins an enum, the build fails if that
 * pipe-list drifts from the Java enum (added/removed/renamed value). This is
 * the single automated guard against the class of drift the review surfaced —
 * e.g. skills silently listing a stale status set while the code enum moves on.
 *
 * <p>Scope rules:
 * <ul>
 *   <li>A pipe-list that does NOT carry a {@code "полный"} completeness marker
 *       is treated as an intentional subset and is exempt (e.g. a screen that
 *       documents only the LOCKED publication states). This keeps the canary
 *       free of false positives; the trade-off is that an unpinned enum can
 *       still drift silently. The one concrete live drift — {@code _global.md}
 *       listing publication statuses without {@code DRAFT} — is pinned
 *       explicitly by {@link #knownDriftGlobalMdPublicationStatusOmitsDraftOnly}
 *       so it is tracked rather than silently exempt. Of the six {@code TRACKED}
 *       enums only {@code RunStatus} is currently pinned via the {@code "полный"}
 *       marker (run.md, run-status-triage.md); the rest are unguarded until a
 *       skill author opts them in.</li>
 *   <li>Tracked enum classes are listed in {@link #TRACKED}. Adding a Java enum
 *       here is always safe: until a skill pins it with {@code "полный"}, it is
 *       simply not checked. Authoring a {@code "полный enum `X`"} line in a
 *       skill flips the canary on for {@code X} from then on.</li>
 *   <li>The test also asserts the canary stays <em>active</em> — at least one
 *       skill pins at least one enum — so deleting every {@code "полный"}
 *       marker would fail the build instead of silently disabling the guard.</li>
 * </ul>
 *
 * <p>No Spring context; enum values are read via reflection so the canary runs
 * in plain unit scope.
 */
class AssistantScreenSkillsDriftCanaryTest {

    /** Java enums the canary knows how to pin. A skill opts an enum in by
     *  writing a {@code "полный"} marker for it. */
    private static final Map<String, Class<? extends Enum<?>>> TRACKED = Map.of(
            "RunStatus", RunStatus.class,
            "GateStatus", GateStatus.class,
            "AcpProcessStatus", AcpProcessStatus.class,
            "PublicationStatus", PublicationStatus.class,
            "NodeExecutionStatus", NodeExecutionStatus.class,
            "RunPublishStatus", RunPublishStatus.class);

    @Test
    void pinnedFullEnumListsInSkillsMatchJavaEnumExactly() throws Exception {
        List<Drift> drifts = new ArrayList<>();
        int pinnedCount = 0;
        for (Path md : skillFiles()) {
            String text = Files.readString(md, StandardCharsets.UTF_8);
            String file = fileName(md);
            for (var entry : TRACKED.entrySet()) {
                String enumName = entry.getKey();
                Set<String> javaValues = lower(javaEnumValues(entry.getValue()));
                for (PinnedList pinned : extractPinnedLists(text, enumName)) {
                    pinnedCount++;
                    Set<String> skillValues = lower(pinned.values);
                    if (!skillValues.equals(javaValues)) {
                        drifts.add(new Drift(file, enumName, pinned.line, javaValues, skillValues));
                    }
                }
            }
        }
        assertTrue(pinnedCount >= 1,
                "canary inactive: no skill pins a tracked enum with a \"полный\" marker; "
                        + "either a marker was deleted or TRACKED/skills are out of sync");

        assertTrue(drifts.isEmpty(),
                "skill↔Java enum drift detected in pinned \"полный\" lists:\n" + render(drifts));
    }

    @Test
    void trackedEnumsAreLoadableAndNonEmpty() {
        // Guard against a renamed/removed enum class silently turning the canary
        // into a no-op (extractPinnedLists would just never find a match).
        for (var entry : TRACKED.entrySet()) {
            Set<String> values = javaEnumValues(entry.getValue());
            assertFalse(values.isEmpty(), entry.getKey() + " has no constants");
            assertEquals(values.size(), lower(values).size(),
                    entry.getKey() + " constants collide after lowercasing");
        }
    }

    /**
     * Self-check of the drift detector: feed synthetic skill markdown that pins a
     * tracked enum with a wrong list (a phantom value + a missing value) and a
     * correct list, and assert exactly one drift surfaces. Without this, a parser
     * bug that silently matched nothing would leave the canary green-but-toothless
     * even as the real skills drift.
     */
    @Test
    void detectorFlagsSyntheticDriftAndIgnoresUnpinnedSubset() {
        String synthetic = """
                Полный enum `GateStatus`:
                  `awaiting_input | submitted | phantom_value`  <!-- missing AWAITING_DECISION etc., adds PHANTOM_VALUE -->

                Контекст LOCKED (`approved | rework_requested`) — это намеренное подмножество, не полный enum.
                """;
        List<PinnedList> pinned = extractPinnedLists(synthetic, "GateStatus");
        assertEquals(1, pinned.size(),
                "only the \"полный\"-marked list is pinned; the bare pipe-list must be ignored");

        Set<String> javaValues = lower(javaEnumValues(GateStatus.class));
        Set<String> skillValues = lower(pinned.get(0).values);
        assertFalse(skillValues.equals(javaValues),
                "the synthetic drift (phantom value + missing values) must be detected as a mismatch");
        assertTrue(skillValues.contains("phantom_value"),
                "the phantom value must be visible in the parsed skill list");
    }

    /**
     * Known-drift pin (#17): {@code _global.md} authoritatively enumerates the
     * publication statuses ("Используй точные значения enum: ... статусы
     * публикации `...`") but OMITS {@code DRAFT}, which is a real
     * {@link PublicationStatus} value. That line carries no {@code "полный"}
     * marker, so the opt-in canary above exempts it; without this pin the drift
     * would be invisible — a green canary on a live, agent-facing bug (an agent
     * reading {@code _global.md} would treat {@code draft} as non-existent).
     *
     * <p>This test pins the CURRENT (drifted) state so:
     * <ul>
     *   <li>the drift is explicit and tracked in the suite, not a silent
     *       false-green;</li>
     *   <li>any FURTHER drift (another status added/removed/renamed) fails the
     *       build — the diff must stay exactly {@code {draft}};</li>
     *   <li>when {@code _global.md} is fixed to include {@code draft} AND gains
     *       a {@code "полный enum PublicationStatus"} marker, this assertion
     *       breaks on purpose: delete it and let the main canary own
     *       {@code PublicationStatus}.</li>
     * </ul>
     * The content fix lives in a skill file (outside this cohort's file scope);
     * this pin is the honest resolution available from the test layer.
     */
    @Test
    void knownDriftGlobalMdPublicationStatusOmitsDraftOnly() throws Exception {
        Path global = skillFiles().stream()
                .filter(p -> p.getFileName().toString().equals("_global.md"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("_global.md skill not found"));
        String text = Files.readString(global, StandardCharsets.UTF_8);
        List<String> listed = extractPublicationStatusList(text);
        assertFalse(listed.isEmpty(),
                "_global.md must list publication statuses (\"статусы публикации `...`\")");

        Set<String> javaValues = lower(javaEnumValues(PublicationStatus.class));
        Set<String> listedLower = lower(listed);
        Set<String> missing = new TreeSet<>(javaValues);
        missing.removeAll(listedLower);
        Set<String> extra = new TreeSet<>(listedLower);
        extra.removeAll(javaValues);

        assertEquals(Set.of("draft"), missing,
                "expected the ONLY known drift to be the omitted DRAFT. If _global.md was "
                        + "fixed (draft added), add a \"полный enum PublicationStatus\" marker "
                        + "to _global.md and delete this known-drift pin so the main canary "
                        + "owns PublicationStatus.");
        assertTrue(extra.isEmpty(),
                "_global.md lists publication statuses unknown to PublicationStatus: " + extra);
    }

    // ---- parsing ----

    private record PinnedList(String line, List<String> values) {}

    private record Drift(String file, String enumName, String line,
                         Set<String> javaValues, Set<String> skillValues) {}

    /**
     * Extract the pipe-lists that pin {@code enumName} as a FULL enum.
     * Two shapes are recognised (both already used by the skills):
     * <ol>
     *   <li><b>inline</b>: {@code "полный `Enum = a|b|c`"} on one line.</li>
     *   <li><b>two-line</b>: {@code "полный enum `Enum`"} on one line, then the
     *       first backtick-enclosed pipe-list on the next non-blank line.</li>
     * </ol>
     */
    private static List<PinnedList> extractPinnedLists(String text, String enumName) {
        List<PinnedList> result = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        // (?iu): Unicode case-insensitive — Java's plain (?i) is ASCII-only, so
        // without the u-flag a capitalized Cyrillic "Полный" would NOT match the
        // lowercase "полный" used in skills.
        Pattern inlineEq = Pattern.compile(
                "(?iu)полный\\s+(?:enum\\s+)?`" + Pattern.quote(enumName)
                        + "\\s*=\\s*([A-Za-z0-9_]+(?:\\s*\\|\\s*[A-Za-z0-9_]+)+)`");
        // anchorOnly demands a closing backtick RIGHT AFTER the enum name, so it
        // never matches inside the inline `Enum = ...` form (no double count).
        Pattern anchorOnly = Pattern.compile(
                "(?iu)полный\\s+(?:enum\\s+)?`" + Pattern.quote(enumName) + "`");
        Pattern pipeList = Pattern.compile(
                "`([A-Za-z0-9_]+(?:\\s*\\|\\s*[A-Za-z0-9_]+)+)`");

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher mEq = inlineEq.matcher(line);
            while (mEq.find()) {
                result.add(new PinnedList(line.trim(), tokenize(mEq.group(1))));
            }
            Matcher mAnchor = anchorOnly.matcher(line);
            if (mAnchor.find()) {
                for (int j = i + 1; j < Math.min(i + 4, lines.length); j++) {
                    if (lines[j].isBlank()) {
                        continue;
                    }
                    Matcher mList = pipeList.matcher(lines[j]);
                    if (mList.find()) {
                        result.add(new PinnedList(lines[j].trim(), tokenize(mList.group(1))));
                    }
                    break;
                }
            }
        }
        return result;
    }

    private static List<String> tokenize(String pipeList) {
        return Stream.of(pipeList.split("\\|"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }

    /**
     * Extract the publication-status pipe-list from {@code _global.md}: anchor
     * on the Russian authority phrase {@code "статусы публикации"} and take the
     * first backtick pipe-list that follows it.
     */
    private static List<String> extractPublicationStatusList(String text) {
        int anchor = text.indexOf("статусы публикации");
        assertTrue(anchor >= 0,
                "_global.md must anchor publication statuses with \"статусы публикации\"");
        Pattern pipe = Pattern.compile("`([A-Za-z0-9_]+(?:\\s*\\|\\s*[A-Za-z0-9_]+)+)`");
        Matcher m = pipe.matcher(text.substring(anchor));
        assertTrue(m.find(),
                "a backtick pipe-list must follow \"статусы публикации\" in _global.md");
        return tokenize(m.group(1));
    }

    private static String render(List<Drift> drifts) {
        StringBuilder sb = new StringBuilder();
        for (Drift d : drifts) {
            sb.append("  • ").append(d.file).append(" › ").append(d.enumName)
                    .append("\n      skill:  ").append(new TreeSet<>(d.skillValues))
                    .append("\n      java:   ").append(new TreeSet<>(d.javaValues))
                    .append("\n      line:   ").append(d.line).append('\n');
        }
        return sb.toString();
    }

    // ---- enum / file plumbing ----

    private static Set<String> javaEnumValues(Class<? extends Enum<?>> enumClass) {
        Set<String> values = new TreeSet<>();
        for (Enum<?> constant : enumClass.getEnumConstants()) {
            values.add(constant.name());
        }
        return values;
    }

    private static Set<String> lower(java.util.Collection<String> values) {
        return values.stream().map(String::toLowerCase).collect(Collectors.toCollection(TreeSet::new));
    }

    private static List<Path> skillFiles() throws Exception {
        URL dir = AssistantScreenSkillsDriftCanaryTest.class.getResource("/assistant/skills");
        assertTrue(dir != null,
                "assistant/skills resource directory not on classpath (run from backend module)");
        Path skillsDir = Paths.get(URI.create(dir.toURI().toString().replace(" ", "%20")));
        try (Stream<Path> stream = Files.list(skillsDir)) {
            return stream
                    .filter(p -> p.toString().endsWith(".md"))
                    .sorted()
                    .collect(Collectors.toList());
        }
    }

    private static String fileName(Path p) {
        return p.getFileName().toString();
    }
}
