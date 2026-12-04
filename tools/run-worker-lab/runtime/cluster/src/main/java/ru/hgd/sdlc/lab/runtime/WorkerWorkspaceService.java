package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.WorkBranchService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WorkerWorkspaceService {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final WorkerRegistryService registry;
    private final RunRepositoryWorkspaceService repositories;
    private final RunWorkspaceBootstrap bootstrap;
    private final WorkBranchService git;
    private final RunUserFileService userFiles;
    private final ObjectMapper json;
    private final WorkerTestControls controls;

    public void saveLaunchFiles(UUID runId, List<UserFilePayload> files) {
        if (!files.isEmpty()) db.update("INSERT INTO run_launch_input(run_id,files_json) VALUES (?,?)", runId, encode(files));
    }

    boolean prepare(RunEntity run) {
        UUID id = run.getId();
        Path root = Path.of(run.getWorkspaceRoot());
        try {
            Files.createDirectories(root);
            Map<String, String> source = pinSources(run);
            if (source == null) return false;
            var storedFiles = db.queryForList("SELECT files_json FROM run_launch_input WHERE run_id=?", String.class, id);
            if (!storedFiles.isEmpty()) {
                List<UserFilePayload> files = json.readValue(storedFiles.getFirst(), new TypeReference<>() {});
                List<String> manifest = userFiles.storeUserFiles(root, files).stream().flatMap(file -> file.entries().stream()).toList();
                run.setContextFileManifestJson(encode(manifest));
            }
            Map<String, String> heads = bootstrap.prepareAssignedWorkspace(run, source);
            bootstrap.requireWorkspaceReady(run, heads);
            String manifest = encode(Map.of("assignment_version", run.getAssignmentVersion(), "repositories", heads,
                    "context_sha256", ChecksumUtil.sha256(Files.readAllBytes(root.resolve(".hgsdlc/context/context-manifest.json")))));
            Files.writeString(root.resolve(".hgsdlc/ready.json"), manifest);
            controls.hit(WorkerTestControls.Point.BEFORE_READY, id);
            return finishReady(run, heads, ChecksumUtil.sha256(manifest));
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot prepare assigned workspace", failure);
        }
    }

    void requireReady(RunEntity run) {
        try {
            String manifest = Files.readString(Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc/ready.json"));
            if (!ChecksumUtil.sha256(manifest).equals(run.getWorkspaceReadyHash())) {
                throw new ConflictException("Workspace readiness hash differs from PostgreSQL");
            }
        } catch (IOException failure) {
            throw new ConflictException("Assigned workspace readiness manifest is missing");
        }
    }

    public void verifyRecoveryInputs(RunEntity run) {
        var inputs = db.queryForList("""
                SELECT DISTINCT a.path, b.sha256 FROM run_input_blob b JOIN run_gate_request q ON q.id=b.request_id
                JOIN gate_instances g ON q.gate_id=g.id JOIN artifact_versions a ON a.node_execution_id=g.node_execution_id
                JOIN node_executions n ON n.id=a.node_execution_id
                WHERE n.current_line AND q.state='APPLIED' AND b.run_id=?
                  AND a.kind='HUMAN_INPUT' AND a.artifact_key=b.artifact_key AND a.checksum=b.sha256
                """, run.getId());
        try {
            Path root = Path.of(run.getWorkspaceRoot()).toRealPath();
            for (var input : inputs) {
                Path path = Path.of((String) input.get("path")).toRealPath();
                if (!path.startsWith(root) || !ChecksumUtil.sha256(Files.readAllBytes(path)).equals(input.get("sha256"))) {
                    throw new ConflictException("Recovery input differs from the accepted Gate artifact");
                }
            }
        } catch (IOException missing) {
            throw new ConflictException("Recovery input or workspace is unavailable");
        }
    }

    private Map<String, String> pinSources(RunEntity run) {
        Map<String, String> pinned = sources(run.getId());
        if (!pinned.isEmpty()) return pinned;
        Map<String, String> resolved = new LinkedHashMap<>();
        for (RunRepositoryWorkspace repository : repositories.repositoriesForRun(run)) {
            resolved.put(repository.alias(), git.resolveAssignedSource(run, repository));
        }
        return transactions.execute(status -> {
            if (!lockCreated(run)) return null;
            resolved.forEach((alias, sha) -> db.update("""
                    INSERT INTO run_repository_source(run_id,alias,source_sha) VALUES (?,?,?) ON CONFLICT DO NOTHING
                    """, run.getId(), alias, sha));
            return sources(run.getId());
        });
    }

    private Map<String, String> sources(UUID id) {
        return db.query("SELECT alias,source_sha FROM run_repository_source WHERE run_id=? ORDER BY alias", rs -> {
            Map<String, String> result = new LinkedHashMap<>();
            while (rs.next()) result.put(rs.getString(1), rs.getString(2));
            return result;
        }, id);
    }

    private boolean lockCreated(RunEntity run) {
        return !db.queryForList("""
                SELECT id FROM runs WHERE id=? AND worker_id=? AND assignment_version=? AND status='CREATED' FOR UPDATE
                """, UUID.class, run.getId(), registry.workerId(), run.getAssignmentVersion()).isEmpty();
    }

    private boolean finishReady(RunEntity run, Map<String, String> heads, String hash) {
        UUID id = run.getId();
        boolean accepted = Boolean.TRUE.equals(transactions.execute(status -> {
            if (!lockCreated(run)) return false;
            for (var entry : heads.entrySet()) {
                db.update("UPDATE run_repositories SET base_head_sha=? WHERE run_id=? AND alias=?",
                        entry.getValue(), id, entry.getKey());
            }
            db.update("""
                    UPDATE runs SET status='QUEUED', queued_reason='workspace_ready', queued_at=clock_timestamp(),
                        started_at=coalesce(started_at,clock_timestamp()), workspace_ready_hash=?, base_head_sha=?,
                        context_file_manifest_json=?, resource_version=resource_version+1
                    WHERE id=?
                    """, hash, heads.values().iterator().next(), run.getContextFileManifestJson(), id);
            return true;
        }));
        registry.trace(id, accepted ? "workspace_ready" : "workspace_ready_rejected",
                "WHERE status=CREATED AND worker_id=" + registry.workerId() + " AND assignment_version=" + run.getAssignmentVersion());
        return accepted;
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Cannot encode workspace inputs", failure);
        }
    }
}
