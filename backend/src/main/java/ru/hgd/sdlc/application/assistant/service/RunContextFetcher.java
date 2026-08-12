package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.AuditQueryResult;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.service.RuntimeQueryService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.project.Project;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// Run-centric context fetch + JSON-body production; authorize-before-fetch is the IDOR gate.
@Slf4j
@Component
@RequiredArgsConstructor
public class RunContextFetcher {

    private static final int NODE_LOG_MAX_LINES = 200;
    private static final int NODE_LOG_MAX_BYTES = 8 * 1024;
    private static final int AUDIT_LIMIT = 10;
    private static final int AUDIT_RUNTIME_LIMIT = 50;
    private static final int AUDIT_PAYLOAD_MAX_CHARS = 1024;
    private static final int RUN_TEXT_FIELD_MAX_CHARS = 1000;
    private static final int NODE_EXEC_LIST_CAP = 50;
    private static final int ARTIFACT_LIST_CAP = 20;
    private static final int RUN_REPO_CAP = 10;
    private static final int GATE_CHANGE_CAP = 50;

    private final AuthorizeUseCase authorizationService;
    private final RuntimeQueryService runtimeQueryService;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    private String toJson(Map<String, Object> m) {
        return AssistantContextRender.json(objectMapper, m);
    }

    // -------------------- STEP 1: RBAC (the IDOR gate) --------------------

    public Authorized authorizeAndCollect(ChatContext context, User user) {
        Authorized authorized = new Authorized();
        if (context == null) {
            return authorized;
        }
        List<ChatContext.EntityId> ids = new ArrayList<>();
        if (context.entityIds() != null) {
            ids.addAll(context.entityIds());
        }
        for (ChatContext.EntityId id : ids) {
            if (id == null || id.type() == null || id.id() == null) {
                continue;
            }
            String type = id.type().trim().toUpperCase();
            String rawId = id.id().trim();
            if (rawId.isEmpty()) {
                continue;
            }
            switch (type) {
                case "RUN" -> {
                    UUID runId = AssistantContextRender.parseUuid(rawId);
                    if (runId != null) {
                        authorized.runsById.computeIfAbsent(runId, rid -> authorizationService.requireRunView(rid, user));
                    }
                }
                case "PROJECT" -> {
                    UUID projectId = AssistantContextRender.parseUuid(rawId);
                    if (projectId != null) {
                        authorized.projectsById.computeIfAbsent(
                                projectId, pid -> authorizationService.requireProjectView(pid, user));
                    }
                }
                default -> {
                    // GATE / SKILL / SUBAGENT / FLOW / BENCHMARK_CASE / unknown -> no fetch.
                }
            }
        }
        return authorized;
    }

    // -------------------- STEP 2: per-RUN fetch + auto-inline --------------------

    public void fetchRunBlocks(
            StringBuilder blocks,
            Authorized authorized,
            User user,
            AssistantScreen screen,
            PageDataFence.Budget budget,
            Map<UUID, GateInstanceEntity> gateByRun,
            Set<UUID> emittedProjectIds,
            ContextDedup dedup
    ) {
        for (RunEntity run : authorized.runsById.values()) {
            appendRunBlock(blocks, run, user, screen, budget, gateByRun, authorized, emittedProjectIds, dedup);
        }
    }

    private void appendRunBlock(
            StringBuilder blocks,
            RunEntity run,
            User user,
            AssistantScreen screen,
            PageDataFence.Budget budget,
            Map<UUID, GateInstanceEntity> gateByRun,
            Authorized authorized,
            Set<UUID> emittedProjectIds,
            ContextDedup dedup
    ) {
        UUID runId = run.getId();
        PageDataFence.appendBlock(blocks, "RUN", String.valueOf(runId), runScalarsJson(run), budget, dedup);
        if (budget.exhausted()) {
            return;
        }

        try {
            runtimeQueryService.findCurrentGate(runId).ifPresent(gate -> {
                gateByRun.put(runId, gate);
                PageDataFence.appendBlock(blocks, "GATE", String.valueOf(gate.getId()), gateJson(gate), budget, dedup);
            });
        } catch (RuntimeException ex) {
            log.debug("assistant context: findCurrentGate failed for run {}: {}", runId, ex.toString());
        }
        if (budget.exhausted()) {
            return;
        }

        try {
            Project project = authorizationService.requireProjectView(run.getProjectId(), user);
            if (project != null) {
                authorized.projectsById.putIfAbsent(project.getId(), project);
                if (emittedProjectIds.add(project.getId())) {
                    PageDataFence.appendBlock(blocks, "PROJECT", String.valueOf(project.getId()), projectJson(project), budget, dedup);
                }
            }
        } catch (RuntimeException ex) {
            log.debug("assistant context: project lookup failed for run {}: {}", runId, ex.toString());
        }
        if (budget.exhausted()) {
            return;
        }

        try {
            int auditLimit = screen == AssistantScreen.AUDIT_RUNTIME ? AUDIT_RUNTIME_LIMIT : AUDIT_LIMIT;
            String auditActorType = screen == AssistantScreen.AUDIT_AGENT ? "AGENT" : null;
            AuditQueryResult audit = runtimeQueryService.findAuditEvents(runId, null, null, auditActorType, null, auditLimit);
            long auditTotal = countAuditSafe(runId);
            PageDataFence.appendBlock(blocks, "AUDIT", String.valueOf(runId), auditJson(audit, auditTotal), budget, dedup);
        } catch (RuntimeException ex) {
            log.debug("assistant context: findAuditEvents failed for run {}: {}", runId, ex.toString());
        }
        if (budget.exhausted()) {
            return;
        }

        try {
            List<NodeExecutionEntity> execs = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
            if (execs != null && !execs.isEmpty()) {
                PageDataFence.appendBlock(blocks, "NODE_EXECUTIONS", String.valueOf(runId),
                        nodeExecutionsJson(execs), budget, dedup);
            }
        } catch (RuntimeException ex) {
            log.debug("assistant context: node-execution list failed for run {}: {}", runId, ex.toString());
        }
        if (budget.exhausted()) {
            return;
        }

        try {
            List<ArtifactVersionEntity> artifacts = runtimeQueryService.findArtifacts(runId);
            if (artifacts != null && !artifacts.isEmpty()) {
                PageDataFence.appendBlock(blocks, "ARTIFACTS_LIST", String.valueOf(runId),
                        artifactsJson(artifacts), budget, dedup);
            }
        } catch (RuntimeException ex) {
            log.debug("assistant context: artifacts list failed for run {}: {}", runId, ex.toString());
        }
        if (budget.exhausted()) {
            return;
        }

        try {
            List<RunRepositoryEntity> repos = runtimeQueryService.findRunRepositories(runId);
            if (repos != null && !repos.isEmpty()) {
                PageDataFence.appendBlock(blocks, "RUN_REPOSITORIES", String.valueOf(runId),
                        runRepositoriesJson(repos), budget, dedup);
            }
        } catch (RuntimeException ex) {
            log.debug("assistant context: run repositories failed for run {}: {}", runId, ex.toString());
        }
        if (budget.exhausted()) {
            return;
        }

        GateInstanceEntity gate = gateByRun.get(runId);
        if (gate != null) {
            try {
                String ask = AssistantContextRender.extractPayloadString(objectMapper, gate.getPayloadJson(), "user_instructions");
                if (ask != null && !ask.isBlank()) {
                    PageDataFence.appendBlock(blocks, "GATE_ASK", String.valueOf(gate.getId()),
                            gateAskJson(ask), budget, dedup);
                }
            } catch (RuntimeException ex) {
                log.debug("assistant context: gate ask failed for run {}: {}", runId, ex.toString());
            }
            if (!budget.exhausted() && screen == AssistantScreen.HUMAN_GATE) {
                try {
                    PageDataFence.appendBlock(blocks, "GATE_CHANGES", String.valueOf(gate.getId()),
                            gateChangesJson(runtimeQueryService.findGateChanges(gate.getId(), user)), budget, dedup);
                } catch (RuntimeException ex) {
                    log.debug("assistant context: gate changes failed for run {}: {}", runId, ex.toString());
                }
            }
        }

        String currentNodeId = run.getCurrentNodeId();
        if (currentNodeId == null || currentNodeId.isBlank()) {
            return;
        }
        try {
            nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, currentNodeId)
                    .ifPresent(nodeExec -> {
                        String content = readNodeLogContent(runId, nodeExec);
                        if (content != null && !content.isBlank()) {
                            PageDataFence.appendBlock(blocks, "NODE_LOG", String.valueOf(nodeExec.getId()),
                                    nodeLogJson(content), budget, dedup);
                        }
                    });
        } catch (RuntimeException ex) {
            log.debug("assistant context: currentNode log lookup failed for run {}: {}", runId, ex.toString());
        }
    }

    private String readNodeLogContent(UUID runId, NodeExecutionEntity nodeExec) {
        try {
            NodeLogResult result = runtimeQueryService.findNodeLog(runId, nodeExec.getId(), 0L);
            return result.content();
        } catch (RuntimeException ex) {
            log.debug("assistant context: readNodeLog failed for run {} node {}: {}",
                    runId, nodeExec.getId(), ex.toString());
            return null;
        }
    }

    // -------------------- JSON body producers (safe scalars only) --------------------

    private String runScalarsJson(RunEntity run) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", run.getId() == null ? null : run.getId().toString());
        m.put("status", run.getStatus() == null ? null : run.getStatus().name());
        m.put("currentNodeId", run.getCurrentNodeId());
        m.put("flowCanonicalName", run.getFlowCanonicalName());
        m.put("projectId", run.getProjectId() == null ? null : run.getProjectId().toString());
        m.put("featureRequest", redactedTextField(run.getFeatureRequest()));
        m.put("aiSessionMode", run.getAiSessionMode() == null ? null : run.getAiSessionMode().apiValue());
        m.put("targetBranch", run.getTargetBranch());
        m.put("workBranch", run.getWorkBranch());
        m.put("createdAt", run.getCreatedAt() == null ? null : run.getCreatedAt().toString());
        m.put("startedAt", run.getStartedAt() == null ? null : run.getStartedAt().toString());
        m.put("finishedAt", run.getFinishedAt() == null ? null : run.getFinishedAt().toString());
        m.put("publishMode", run.getPublishMode() == null ? null : run.getPublishMode().name());
        m.put("acpProcessStatus", run.getAcpProcessStatus() == null ? null : run.getAcpProcessStatus().name());
        m.put("acpProcessCommand", redactedTextField(run.getAcpProcessCommand()));
        m.put("acpProcessPid", run.getAcpProcessPid());
        m.put("errorCode", run.getErrorCode());
        m.put("errorMessage", redactedTextField(run.getErrorMessage()));
        return toJson(m);
    }

    /** Redact + head-cap a free-text Run-Info field (null-safe). */
    private String redactedTextField(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return SecretRedactor.redact(AssistantContextRender.capHead(raw, RUN_TEXT_FIELD_MAX_CHARS));
    }

    private String gateJson(GateInstanceEntity gate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", gate.getId() == null ? null : gate.getId().toString());
        m.put("status", gate.getStatus() == null ? null : gate.getStatus().name());
        m.put("gateKind", gate.getGateKind() == null ? null : gate.getGateKind().name());
        m.put("nodeId", gate.getNodeId());
        m.put("assigneeRole", gate.getAssigneeRole());
        m.put("openedAt", gate.getOpenedAt() == null ? null : gate.getOpenedAt().toString());
        return toJson(m);
    }

    public String projectJson(Project project) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", project.getId() == null ? null : project.getId().toString());
        m.put("name", project.getName());
        m.put("status", project.getStatus() == null ? null : project.getStatus().name());
        return toJson(m);
    }

    private String auditJson(AuditQueryResult audit, long auditTotal) {
        List<Map<String, Object>> events = new ArrayList<>();
        if (audit != null && audit.events() != null) {
            for (AuditEventEntity e : audit.events()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("sequenceNo", e.getSequenceNo());
                m.put("eventType", e.getEventType());
                m.put("eventTime", e.getEventTime() == null ? null : e.getEventTime().toString());
                m.put("actorType", e.getActorType() == null ? null : e.getActorType().name());
                m.put("actorId", e.getActorId());
                m.put("nodeExecutionId", e.getNodeExecutionId() == null ? null : e.getNodeExecutionId().toString());
                m.put("gateId", e.getGateId() == null ? null : e.getGateId().toString());
                String payload = redactedPayload(e.getPayloadJson());
                if (payload != null) {
                    m.put("payload", payload);
                }
                events.add(m);
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        if (auditTotal >= 0) {
            root.put("total", auditTotal);
        }
        root.put("events", events);
        return toJson(root);
    }

    private long countAuditSafe(UUID runId) {
        try {
            return runtimeQueryService.countAuditEvents(runId);
        } catch (RuntimeException ex) {
            return -1L;
        }
    }

    private String nodeExecutionsJson(List<NodeExecutionEntity> executions) {
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        if (executions != null) {
            for (NodeExecutionEntity e : executions) {
                if (e == null || n >= NODE_EXEC_LIST_CAP) {
                    n++;
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("nodeId", e.getNodeId());
                m.put("nodeKind", e.getNodeKind());
                m.put("attemptNo", e.getAttemptNo());
                m.put("status", e.getStatus() == null ? null : e.getStatus().name());
                m.put("startedAt", e.getStartedAt() == null ? null : e.getStartedAt().toString());
                m.put("finishedAt", e.getFinishedAt() == null ? null : e.getFinishedAt().toString());
                m.put("durationMs", durationMs(e));
                m.put("errorCode", e.getErrorCode());
                items.add(m);
                n++;
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > NODE_EXEC_LIST_CAP);
        root.put("nodes", items);
        return toJson(root);
    }

    private static long durationMs(NodeExecutionEntity e) {
        if (e == null || e.getStartedAt() == null || e.getFinishedAt() == null) {
            return -1L;
        }
        return Duration.between(e.getStartedAt(), e.getFinishedAt()).toMillis();
    }

    private String artifactsJson(List<ArtifactVersionEntity> artifacts) {
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        if (artifacts != null) {
            for (ArtifactVersionEntity a : artifacts) {
                if (a == null || n >= ARTIFACT_LIST_CAP) {
                    n++;
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("artifactKey", a.getArtifactKey());
                m.put("nodeId", a.getNodeId());
                m.put("scope", a.getScope() == null ? null : a.getScope().name());
                m.put("kind", a.getKind() == null ? null : a.getKind().name());
                m.put("sizeBytes", a.getSizeBytes());
                m.put("versionNo", a.getVersionNo());
                m.put("createdAt", a.getCreatedAt() == null ? null : a.getCreatedAt().toString());
                items.add(m);
                n++;
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > ARTIFACT_LIST_CAP);
        root.put("artifacts", items);
        return toJson(root);
    }

    private String runRepositoriesJson(List<RunRepositoryEntity> repos) {
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        if (repos != null) {
            for (RunRepositoryEntity r : repos) {
                if (r == null || n >= RUN_REPO_CAP) {
                    n++;
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("alias", r.getAlias());
                m.put("targetBranch", r.getTargetBranch());
                m.put("workBranch", r.getWorkBranch());
                m.put("publishStatus", r.getPublishStatus() == null ? null : r.getPublishStatus().name());
                m.put("pushStatus", r.getPushStatus() == null ? null : r.getPushStatus().name());
                m.put("prStatus", r.getPrStatus() == null ? null : r.getPrStatus().name());
                m.put("publishCommitSha", r.getPublishCommitSha());
                m.put("prUrl", r.getPrUrl());
                m.put("prNumber", r.getPrNumber());
                items.add(m);
                n++;
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("repositories", items);
        return toJson(root);
    }

    private String gateAskJson(String ask) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userInstructions", redactedTextField(ask));
        return toJson(m);
    }

    private String gateChangesJson(GateChangesResult changes) {
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("filesChanged", changes.filesChanged());
        summary.put("addedLines", changes.addedLines());
        summary.put("removedLines", changes.removedLines());
        summary.put("statusLabel", changes.statusLabel());
        root.put("gitSummary", summary);
        List<Map<String, Object>> gitChanges = new ArrayList<>();
        int gn = 0;
        if (changes.gitChanges() != null) {
            for (GitChangeEntry g : changes.gitChanges()) {
                if (g == null || gn >= GATE_CHANGE_CAP) {
                    gn++;
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("repoAlias", g.repoAlias());
                m.put("path", g.path());
                m.put("status", g.status());
                m.put("added", g.added());
                m.put("removed", g.removed());
                m.put("binary", g.binary());
                m.put("produced", g.produced());
                gitChanges.add(m);
                gn++;
            }
        }
        root.put("gitChanges", gitChanges);
        List<Map<String, Object>> runScope = new ArrayList<>();
        int rn = 0;
        if (changes.runScopeChanges() != null) {
            for (RunScopeChangeEntry r : changes.runScopeChanges()) {
                if (r == null || rn >= GATE_CHANGE_CAP) {
                    rn++;
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("path", r.path());
                m.put("status", r.status());
                m.put("sizeBytes", r.sizeBytes());
                runScope.add(m);
                rn++;
            }
        }
        root.put("runScopeChanges", runScope);
        return toJson(root);
    }

    /** Node-log content: tail-cap (min last 200 lines, last 16 KiB), then redact. */
    private String nodeLogJson(String rawContent) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("content", SecretRedactor.redact(AssistantContextRender.tailOf(rawContent, NODE_LOG_MAX_LINES, NODE_LOG_MAX_BYTES)));
        return toJson(m);
    }

    /**
     * Redact an audit payload JSON via tree-walk (preserves JSON validity for
     * payloads that fit under {@code AUDIT_PAYLOAD_MAX_CHARS}), then head-cap.
     */
    private String redactedPayload(String rawPayloadJson) {
        if (rawPayloadJson == null || rawPayloadJson.isBlank()) {
            return null;
        }
        return AssistantContextRender.capHead(SecretRedactor.redactJson(rawPayloadJson), AUDIT_PAYLOAD_MAX_CHARS);
    }

    /** Authorized entity view produced by {@link #authorizeAndCollect}. */
    public static final class Authorized {
        final Map<UUID, RunEntity> runsById = new LinkedHashMap<>();
        final Map<UUID, Project> projectsById = new LinkedHashMap<>();

        public RunEntity firstRun() {
            return runsById.values().stream().findFirst().orElse(null);
        }

        public Map<UUID, Project> projectsById() {
            return projectsById;
        }

        public Map<UUID, RunEntity> runsById() {
            return runsById;
        }
    }
}
