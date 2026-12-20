package ru.hgd.sdlc.adapters.persistence.execution.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.event.RunReadSection;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Versioned read state with typed access to the known fields and lossless storage of additions. */
public final class RunReadState {
    private static final Logger log = LoggerFactory.getLogger(RunReadState.class);
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build();
    private static final int SCHEMA_VERSION = 1;

    private final ObjectNode document;
    private final ObjectNode revisions;
    private List<RunPrStateView> pullRequests;

    private RunReadState(ObjectNode document, ObjectNode revisions, List<RunPrStateView> pullRequests) {
        this.document = document;
        this.revisions = revisions;
        this.pullRequests = pullRequests;
    }

    /** Interpret a projection only when every global revision is covered. */
    public static Optional<RunReadState> read(UUID runId, Long revision, String json) {
        if (revision == null) {
            log.debug("No Run read revision for {}", runId);
            return Optional.empty();
        }
        return parse(runId, revision, json).filter(state -> {
            if (state.covers(revision)) return true;
            log.debug("Run read state for {} does not cover revision {}", runId, revision);
            return false;
        });
    }

    static Optional<RunReadState> parse(UUID runId, long revision, String json) {
        try {
            if (json == null || !(JSON.readTree(json) instanceof ObjectNode document)) {
                throw new IllegalArgumentException("Expected a JSON object");
            }
            if (document.isEmpty()) {
                document.put("schemaVersion", SCHEMA_VERSION).put("trackedRevision", revision);
                ObjectNode sections = document.putObject("revisions");
                for (RunReadSection section : RunReadSection.values()) sections.put(section.key(), revision);
            }
            if (!document.path("schemaVersion").isIntegralNumber()
                    || !document.path("schemaVersion").canConvertToInt()
                    || document.path("schemaVersion").intValue() != SCHEMA_VERSION) {
                throw new IllegalArgumentException("Unsupported read state schema version");
            }
            long tracked = readRevision(document.path("trackedRevision"));
            if (!(document.get("revisions") instanceof ObjectNode sections)) {
                throw new IllegalArgumentException("Missing section revisions");
            }
            for (RunReadSection section : RunReadSection.values()) {
                if (readRevision(sections.path(section.key())) > tracked) {
                    throw new IllegalArgumentException("Section revision exceeds tracked revision");
                }
            }
            return Optional.of(new RunReadState(document, sections, parsePullRequests(document.get("pullRequests"))));
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            // The original JSON stays in the revision row for diagnosis and possible repair.
            log.warn("Invalid or unsupported Run read state for {} (revision {}): {}", runId, revision,
                    ex instanceof JsonProcessingException ? "Malformed JSON" : ex.getMessage());
            return Optional.empty();
        }
    }

    private static long readRevision(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw new IllegalArgumentException("Invalid revision");
        }
        return value.longValue();
    }

    private static List<RunPrStateView> parsePullRequests(JsonNode value) {
        if (value == null) return null;
        if (!value.isArray()) throw new IllegalArgumentException("Invalid pull request observation");
        List<RunPrStateView> result = new ArrayList<>();
        Set<String> aliases = new HashSet<>();
        for (JsonNode observation : value) {
            String alias = text(observation, "alias");
            if (alias == null || !aliases.add(alias)) throw new IllegalArgumentException("Invalid repository alias");
            JsonNode number = observation.path("prNumber");
            if (!number.isNull() && (!number.isIntegralNumber() || !number.canConvertToInt())) {
                throw new IllegalArgumentException("Invalid pull request number");
            }
            JsonNode unavailable = observation.path("unavailable");
            if (!unavailable.isBoolean()) throw new IllegalArgumentException("Invalid unavailable flag");
            result.add(new RunPrStateView(alias, text(observation, "prUrl"), number.isNull() ? null : number.intValue(),
                    bool(observation, "merged"), bool(observation, "closed"), text(observation, "mergeCommitSha"),
                    unavailable.booleanValue()));
        }
        return List.copyOf(result);
    }

    private static String text(JsonNode node, String key) {
        JsonNode value = node.path(key);
        if (value.isNull()) return null;
        if (!value.isTextual()) throw new IllegalArgumentException("Invalid pull request text field");
        return value.textValue();
    }

    private static Boolean bool(JsonNode node, String key) {
        JsonNode value = node.path(key);
        if (value.isNull()) return null;
        if (!value.isBoolean()) throw new IllegalArgumentException("Invalid pull request boolean field");
        return value.booleanValue();
    }

    boolean covers(long revision) {
        return document.path("trackedRevision").longValue() == revision;
    }

    public Map<String, Long> sectionRevisions() {
        Map<String, Long> result = new LinkedHashMap<>();
        for (RunReadSection section : RunReadSection.values()) {
            result.put(section.key(), revisions.path(section.key()).longValue());
        }
        return Map.copyOf(result);
    }

    public Optional<List<RunPrStateView>> pullRequests() {
        return Optional.ofNullable(pullRequests);
    }

    boolean observationChanged(long revision, List<RunPrStateView> observation) {
        if (observation == null) return pullRequests != null;
        return !covers(revision) || pullRequests == null
                || !new HashSet<>(pullRequests).equals(new HashSet<>(observation));
    }

    String advance(long previous, long revision, Set<RunReadSection> changed,
                   boolean replaceObservation, List<RunPrStateView> observation) {
        Set<RunReadSection> invalidated = changed;
        if (!covers(previous)) {
            invalidated = EnumSet.allOf(RunReadSection.class);
            // An older writer may have changed the publication identity during the gap.
            document.remove("pullRequests");
            pullRequests = null;
        }
        if (replaceObservation) {
            replacePullRequests(observation);
        }
        for (RunReadSection section : invalidated) revisions.put(section.key(), revision);
        if (replaceObservation) revisions.put(RunReadSection.PULL_REQUESTS.key(), revision);
        document.put("trackedRevision", revision);
        return document.toString();
    }

    private void replacePullRequests(List<RunPrStateView> observations) {
        if (observations == null) {
            document.remove("pullRequests");
        } else {
            var oldValues = document.get("pullRequests");
            var updated = document.putArray("pullRequests");
            for (RunPrStateView observation : observations) {
                ObjectNode value = JSON.valueToTree(observation);
                if (oldValues != null) {
                    for (int i = 0; i < pullRequests.size(); i++) {
                        RunPrStateView old = pullRequests.get(i);
                        if (old.alias().equals(observation.alias()) && Objects.equals(old.prUrl(), observation.prUrl())
                                && Objects.equals(old.prNumber(), observation.prNumber())) {
                            ObjectNode merged = ((ObjectNode) oldValues.get(i)).deepCopy();
                            value = merged.setAll(value);
                            break;
                        }
                    }
                }
                updated.add(value);
            }
        }
        pullRequests = observations;
    }
}
