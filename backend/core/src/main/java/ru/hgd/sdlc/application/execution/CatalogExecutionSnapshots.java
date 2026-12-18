package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillVersionQueries;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentVersionQueries;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowVersionQueries;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.service.FrozenDebugContinuation;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileRole;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Catalog content owned by an execution, independently of the current catalog. */
@RequiredArgsConstructor
public class CatalogExecutionSnapshots implements ru.hgd.sdlc.application.settings.port.out.CatalogRepairSnapshotGuard {
    private final SkillVersionQueries skills;
    private final SubagentVersionQueries subagents;
    private final FlowVersionQueries flows;
    private final SkillPackageService packages;
    private final FlowYamlParser parser;
    private final JsonPayloads json;
    private final JdbcTemplate jdbc;
    private final CatalogOperationLeaseStore catalogLock;

    public record SkillPackage(SkillVersion version, List<SkillFileEntity> files) {}

    public record Snapshot(FlowVersion benchmarkFlow, Map<String, SkillPackage> skills,
                           Map<String, SubagentVersion> subagents) {
        public Snapshot {
            skills = Collections.unmodifiableMap(new LinkedHashMap<>(skills));
            subagents = Collections.unmodifiableMap(new LinkedHashMap<>(subagents));
        }

        public SkillPackage skill(String ref) {
            SkillPackage value = skills.get(ref);
            if (value == null || value.version() == null || !ref.equals(value.version().getCanonicalName())) {
                throw new ValidationException("Stored execution Skill is missing: " + ref);
            }
            return value;
        }

        public SubagentVersion subagent(String ref) {
            SubagentVersion value = subagents.get(ref);
            if (value == null || !ref.equals(value.getCanonicalName())) {
                throw new ValidationException("Stored execution Subagent is missing: " + ref);
            }
            return value;
        }
    }

    public Snapshot read(String value) {
        return value == null ? null : json.parse(value, Snapshot.class);
    }

    @Transactional
    public String captureRun(FlowVersion prepared, FlowModel flow, Snapshot benchmark) {
        if (benchmark == null) {
            catalogLock.lockForSnapshot();
            if (prepared != null) {
                FlowVersion current = flows.findFirstByCanonicalName(prepared.getCanonicalName()).orElse(null);
                if (current == null || !Objects.equals(current.getId(), prepared.getId())
                        || current.getResourceVersion() != prepared.getResourceVersion()) {
                    throw new ConflictException("Flow changed before Run admission: " + prepared.getCanonicalName());
                }
            }
        }
        return json.toJson(capture(flow, benchmark, null, List.of(), List.of(), benchmark != null));
    }

    @Transactional
    public String captureContinuation(String flowSnapshot, String previousSnapshot) {
        catalogLock.lockForSnapshot();
        return json.toJson(capture(json.parse(flowSnapshot, FlowModel.class), read(previousSnapshot), null,
                List.of(), List.of(), false));
    }

    @Transactional
    public String captureBenchmark(FlowVersion prepared, List<String> judgeSkills, List<String> judgeSubagents) {
        catalogLock.lockForSnapshot();
        FlowVersion current = flows.findFirstByCanonicalName(prepared.getCanonicalName()).orElseThrow(() ->
                new ValidationException("Benchmark Flow is missing: " + prepared.getCanonicalName()));
        if (!Objects.equals(current.getId(), prepared.getId()) || current.getResourceVersion() != prepared.getResourceVersion()) {
            throw new ConflictException("Benchmark Flow changed before start: " + prepared.getCanonicalName());
        }
        return captureBenchmark(current, judgeSkills, judgeSubagents, null);
    }

    private String captureBenchmark(FlowVersion flow, List<String> judgeSkills, List<String> judgeSubagents,
                                    Snapshot previous) {
        FlowModel model = parser.parse(StoredCatalogContent.resolveFlowYaml(flow));
        model.setCodingAgent(flow.getCodingAgent());
        return json.toJson(capture(model, previous, flow, judgeSkills, judgeSubagents, false));
    }

    private Snapshot capture(FlowModel flow, Snapshot previous, FlowVersion benchmarkFlow,
                             List<String> judgeSkills, List<String> judgeSubagents, boolean frozenOnly) {
        Set<String> skillRefs = new LinkedHashSet<>(judgeSkills);
        Set<String> subagentRefs = new LinkedHashSet<>(judgeSubagents);
        if (flow != null && flow.getNodes() != null) {
            for (var node : flow.getNodes()) {
                if (node.getSkillRefs() != null) skillRefs.addAll(node.getSkillRefs());
                if (node.getSubagentRefs() != null) subagentRefs.addAll(node.getSubagentRefs());
            }
        }
        skillRefs.removeIf(ref -> ref == null || ref.isBlank());
        subagentRefs.removeIf(ref -> ref == null || ref.isBlank());
        Map<String, SkillPackage> savedSkills = new LinkedHashMap<>();
        Map<String, SubagentVersion> savedSubagents = new LinkedHashMap<>();
        // A debug continuation may re-use any previously captured resource, including resources
        // which were temporarily removed from the edited Flow.
        if (previous != null && !frozenOnly) {
            savedSkills.putAll(previous.skills());
            savedSubagents.putAll(previous.subagents());
        }
        for (String ref : skillRefs) {
            SkillPackage pkg;
            if (previous != null && (frozenOnly || previous.skills().containsKey(ref))) {
                pkg = previous.skill(ref);
            } else {
                SkillVersion version = skills.findFirstByCanonicalName(ref).orElseThrow(() ->
                        new ValidationException("Skill not found for execution snapshot: " + ref));
                List<SkillFileEntity> files = skills.findBySkillVersionIdOrderByPathAsc(version.getId());
                // Only the pre-package Markdown checksum proves that a single file is the entire version.
                if (files.isEmpty() && StoredCatalogContent.hasInlineContent(version.getSkillMarkdown())) {
                    String markdown = version.getSkillMarkdown();
                    StoredCatalogContent.requireChecksum(version.getChecksum(), ChecksumUtil.sha256(markdown), ref);
                    files = List.of(SkillFileEntity.builder().id(version.getId()).skillVersionId(version.getId())
                            .path("SKILL.md").role(SkillFileRole.INSTRUCTION).mediaType("text/markdown")
                            .textContent(markdown).sizeBytes(markdown.getBytes(StandardCharsets.UTF_8).length).build());
                }
                pkg = new SkillPackage(version, files);
            }
            requireProvider(flow, pkg.version().getCodingAgent(), ref);
            StoredCatalogContent.verifySkillPackage(packages, pkg.version(), pkg.files());
            savedSkills.put(ref, pkg);
        }
        for (String ref : subagentRefs) {
            SubagentVersion version = previous != null && (frozenOnly || previous.subagents().containsKey(ref))
                    ? previous.subagent(ref) : subagents.findFirstByCanonicalName(ref).orElseThrow(() ->
                            new ValidationException("Subagent not found for execution snapshot: " + ref));
            requireProvider(flow, version.getCodingAgent(), ref);
            StoredCatalogContent.resolveSubagentDefinition(version);
            savedSubagents.put(ref, version);
        }
        return new Snapshot(benchmarkFlow, savedSkills, savedSubagents);
    }

    private static void requireProvider(FlowModel flow, Enum<?> provider, String ref) {
        if (flow == null || provider == null || !provider.name().equalsIgnoreCase(flow.getCodingAgent())) {
            throw new ValidationException("Catalog resource provider does not match the Flow coding agent: " + ref);
        }
    }

    @Transactional
    public Snapshot ensureRunSnapshot(RunEntity run) {
        if (run.getCatalogSnapshotJson() != null) return read(run.getCatalogSnapshotJson());
        catalogLock.lockForSnapshot();
        String stored = jdbc.queryForObject("SELECT catalog_snapshot_json FROM runs WHERE id=? FOR UPDATE",
                String.class, run.getId());
        if (stored == null) {
            String flow = jdbc.queryForObject("SELECT flow_snapshot_json FROM runs WHERE id=?", String.class, run.getId());
            stored = captureContinuation(flow, null);
            saveRunSnapshot(run.getId(), stored);
        }
        run.setCatalogSnapshotJson(stored);
        return read(stored);
    }

    /** The Hibernate column is immutable for ordinary Run saves, allowing migration/backfill and debug continuation. */
    public void saveRunSnapshot(UUID id, String snapshot) {
        jdbc.update("UPDATE runs SET catalog_snapshot_json=? WHERE id=?", snapshot, id);
    }

    @Transactional
    public Snapshot ensureBenchmarkSnapshot(UUID id) {
        String stored = jdbc.queryForObject("SELECT catalog_snapshot_json FROM benchmark_runs WHERE id=?", String.class, id);
        if (stored != null) {
            return read(stored);
        }
        catalogLock.lockForSnapshot();
        var inputs = jdbc.queryForMap("""
                SELECT b.catalog_snapshot_json,b.challenger_flow,j.skills_json,j.subagents_json
                FROM benchmark_runs b JOIN benchmark_judge_configs j ON j.id=b.judge_config_id WHERE b.id=?
                """, id);
        stored = (String) inputs.get("catalog_snapshot_json");
        if (stored == null) {
            String name = (String) inputs.get("challenger_flow");
            FlowVersion flow = flows.findFirstByCanonicalName(name).orElseThrow(() ->
                    new ValidationException("Benchmark Flow is missing: " + name));
            stored = captureBenchmark(flow, List.of(json.parse((String) inputs.get("skills_json"), String[].class)),
                    List.of(json.parse((String) inputs.get("subagents_json"), String[].class)), null);
            jdbc.update("UPDATE benchmark_runs SET catalog_snapshot_json=? WHERE id=? AND catalog_snapshot_json IS NULL", stored, id);
        }
        return read(stored);
    }

    /** Backfill legacy snapshots while the repair transaction still owns the catalog. */
    @Transactional
    public void backfillMissing() {
        catalogLock.lockForSnapshot();
        jdbc.query("""
                SELECT id, flow_snapshot_json FROM runs WHERE catalog_snapshot_json IS NULL AND cleared_at IS NULL
                    AND (status NOT IN ('COMPLETED', 'CANCELLED') OR debug_mode = TRUE)
                """, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
            UUID id = row.getObject("id", UUID.class);
            String payload = captureContinuation(row.getString("flow_snapshot_json"), null);
            jdbc.update("UPDATE runs SET catalog_snapshot_json=? WHERE id=? AND catalog_snapshot_json IS NULL", payload, id);
        });
        jdbc.query("""
                SELECT b.id,b.challenger_flow,j.skills_json,j.subagents_json FROM benchmark_runs b
                    JOIN benchmark_judge_configs j ON j.id=b.judge_config_id
                WHERE b.status='RUNNING' AND b.catalog_snapshot_json IS NULL
                """, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
            UUID id = row.getObject("id", UUID.class);
            String name = row.getString("challenger_flow");
            FlowVersion flow = flows.findFirstByCanonicalName(name).orElseThrow(() ->
                    new ValidationException("Benchmark Flow is missing: " + name));
            String payload = captureBenchmark(flow, List.of(json.parse(row.getString("skills_json"), String[].class)),
                    List.of(json.parse(row.getString("subagents_json"), String[].class)), null);
            jdbc.update("UPDATE benchmark_runs SET catalog_snapshot_json=? WHERE id=? AND catalog_snapshot_json IS NULL", payload, id);
        });
        jdbc.query("""
                SELECT d.id,d.frozen_payload_json,r.catalog_snapshot_json FROM debug_continuations d
                    JOIN runs r ON r.id=d.run_id WHERE d.status IN ('PREPARED','RESTORING','NEEDS_RESTORE')
                """, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
            FrozenDebugContinuation saved = json.parse(row.getString("frozen_payload_json"), FrozenDebugContinuation.class);
            if (saved.catalogSnapshotJson() == null) {
                String payload = captureContinuation(saved.snapshotJson(), row.getString("catalog_snapshot_json"));
                var updated = new FrozenDebugContinuation(saved.checkpoint(), saved.snapshotJson(), saved.requestBodyJson(), payload);
                jdbc.update("UPDATE debug_continuations SET frozen_payload_json=? WHERE id=?",
                        json.toJson(updated), row.getObject("id", UUID.class));
            }
        });
    }
}
