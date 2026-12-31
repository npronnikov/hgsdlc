package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class OwnedRunCreationRepositoryImpl implements OwnedRunCreationRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final RunChangeRecorder changes;
    private final RuntimePersistenceDialect dialect;

    public OwnedRunCreationRepositoryImpl(NamedParameterJdbcTemplate jdbc, RunChangeRecorder changes) {
        this.jdbc = jdbc;
        this.changes = changes;
        dialect = RuntimePersistenceDialect.from(jdbc.getJdbcTemplate());
    }

    @Override
    public void insertRun(RunEntity run, String workerId) {
        // The pre-cutover JPA mapping is shared with databases that have yet to add worker_id.
        jdbc.update("""
                INSERT INTO runs (
                    id, project_id, worker_id, target_branch, flow_canonical_name, flow_snapshot_json, catalog_snapshot_json,
                    debug_flow_baseline_json, model_resolution_json, checkpoint_mode, mcp_snapshot_json,
                    launch_source, benchmark_protected, ai_session_mode, run_session_id, publish_mode,
                    work_branch, publish_status, status, current_node_id, feature_request, environment_json,
                    launch_params_json, context_file_manifest_json, workspace_root, schedule_id,
                    scheduled_for, created_by, api_key_id, created_at, gate_mode, debug_mode
                ) VALUES (
                    :id, :projectId, :workerId, :targetBranch, :flowName, :flowSnapshot, :catalogSnapshot,
                    :debugBaseline, :modelResolution, :checkpointMode, :mcpSnapshot,
                    :launchSource, :benchmarkProtected, :sessionMode, :sessionId, :publishMode,
                    :workBranch, :publishStatus, :status, :nodeId, :featureRequest, :environment,
                    :launchParams, :contextManifest, :workspaceRoot, :scheduleId,
                    :scheduledFor, :createdBy, :apiKeyId, :createdAt, :gateMode, :debugMode
                )
                """, new MapSqlParameterSource()
                .addValue("id", run.getId())
                .addValue("projectId", run.getProjectId())
                .addValue("workerId", workerId)
                .addValue("targetBranch", run.getTargetBranch())
                .addValue("flowName", run.getFlowCanonicalName())
                .addValue("flowSnapshot", run.getFlowSnapshotJson())
                .addValue("catalogSnapshot", run.getCatalogSnapshotJson())
                .addValue("debugBaseline", run.getDebugFlowBaselineJson())
                .addValue("modelResolution", run.getModelResolutionJson())
                .addValue("checkpointMode", run.getCheckpointMode())
                .addValue("mcpSnapshot", run.getMcpSnapshotJson())
                .addValue("launchSource", run.getLaunchSource().name())
                .addValue("benchmarkProtected", run.isBenchmarkProtected())
                .addValue("sessionMode", run.getAiSessionMode().apiValue())
                .addValue("sessionId", run.getRunSessionId())
                .addValue("publishMode", run.getPublishMode().name())
                .addValue("workBranch", run.getWorkBranch())
                .addValue("publishStatus", run.getPublishStatus().name())
                .addValue("status", run.getStatus().name())
                .addValue("nodeId", run.getCurrentNodeId())
                .addValue("featureRequest", run.getFeatureRequest())
                .addValue("environment", run.getEnvironmentJson())
                .addValue("launchParams", run.getLaunchParamsJson())
                .addValue("contextManifest", run.getContextFileManifestJson())
                .addValue("workspaceRoot", run.getWorkspaceRoot())
                .addValue("scheduleId", run.getScheduleId())
                .addValue("scheduledFor", scheduledFor(run.getScheduledFor()),
                        dialect == RuntimePersistenceDialect.H2 ? Types.TIMESTAMP_WITH_TIMEZONE : Types.TIMESTAMP)
                .addValue("createdBy", run.getCreatedBy())
                .addValue("apiKeyId", run.getApiKeyId())
                .addValue("createdAt", Timestamp.from(run.getCreatedAt()))
                .addValue("gateMode", run.getGateMode().name())
                .addValue("debugMode", run.isDebugMode()));
        changes.record(run.getId(), RunChangeKind.CREATED);
    }

    private Object scheduledFor(Instant instant) {
        if (instant == null) {
            return null;
        }
        // H2 reads an Instant from TIMESTAMP in the session timezone; PostgreSQL uses UTC for the JPA mapping.
        return dialect == RuntimePersistenceDialect.H2 ? instant.atOffset(ZoneOffset.UTC)
                : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public List<LaunchInput> findLaunchInputs(UUID runId) {
        return jdbc.query("""
                SELECT file_no, file_name, content FROM run_input_files
                WHERE run_id = :runId AND source_id = :runId AND gate_id IS NULL ORDER BY file_no
                """, Map.of("runId", runId), (row, index) ->
                new LaunchInput(row.getInt("file_no"), row.getString("file_name"), row.getBytes("content")));
    }

    @Override
    public void insertLaunchFile(UUID runId, int ordinal, String name, byte[] originalBytes) {
        jdbc.update("""
                INSERT INTO run_input_files (run_id, source_id, file_no, file_name, content)
                VALUES (:runId, :runId, :ordinal, :name, :content)
                """, new MapSqlParameterSource()
                .addValue("runId", runId)
                .addValue("ordinal", ordinal)
                .addValue("name", name)
                .addValue("content", originalBytes));
    }
}
