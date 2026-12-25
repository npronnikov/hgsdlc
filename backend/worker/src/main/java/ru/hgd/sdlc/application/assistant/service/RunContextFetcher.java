package ru.hgd.sdlc.application.assistant.service;

import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.model.ChatChange;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.port.in.RunAttemptContextViews;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditPageView;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.port.in.AssistantRunWorkspaceContext;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.application.execution.port.in.RunContextReadViews;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ArtifactView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;
import ru.hgd.sdlc.domain.project.Project;

import java.io.IOException;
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
public class RunContextFetcher {

    private static final int NODE_LOG_MAX_LINES = 200;
    private static final int NODE_LOG_MAX_BYTES = 8 * 1024;
    private static final int AUDIT_LIMIT = 10;
    private static final int AUDIT_RUNTIME_LIMIT = 50;
    // Wide DESC window scanned on run screens before the failure-first audit selection.
    private static final int AUDIT_SCAN_LIMIT = 50;
    private static final int AUDIT_PAYLOAD_MAX_CHARS = 1024;
    private static final int RUN_TEXT_FIELD_MAX_CHARS = 1000;
    private static final int NODE_FIELD_MAX_CHARS = 400;
    private static final int NODE_EXEC_LIST_CAP = 50;
    private static final int ARTIFACT_LIST_CAP = 20;
    private static final int RUN_REPO_CAP = 10;
    private static final int GATE_CHANGE_CAP = 50;
    private static final int FLOW_NODES_CAP = 30;
    private static final int FLOW_LIST_CAP = 8;
    private static final int FLOW_TITLE_MAX_CHARS = 80;

    private final AuthorizationViews authorizationService;
    private final ProjectAccess projectAccess;
    private final RunContextReadViews runReads;
    private final AssistantRunWorkspaceContext workspace;
    private final RunAttemptContextViews attempts;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @Autowired
    public RunContextFetcher(AuthorizationViews authorizationService, ProjectAccess projectAccess, RuntimeReadViews runReads,
            AssistantRunWorkspaceContext workspace, RunAttemptContextViews attempts,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this(authorizationService, projectAccess, (RunContextReadViews) runReads, workspace, attempts, objectMapper);
    }

    private RunContextFetcher(AuthorizationViews authorizationService, ProjectAccess projectAccess, RunContextReadViews runReads,
            AssistantRunWorkspaceContext workspace, RunAttemptContextViews attempts,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.authorizationService = authorizationService;
        this.projectAccess = projectAccess;
        this.runReads = runReads;
        this.workspace = workspace;
        this.attempts = attempts;
        this.objectMapper = objectMapper;
    }

    public <T extends RunContextReadViews & AssistantRunWorkspaceContext> RunContextFetcher(
            AuthorizationViews authorizationService, ProjectAccess projectAccess, T runtime, RunAttemptContextViews attempts,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this(authorizationService, projectAccess, runtime, runtime, attempts, objectMapper);
    }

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
                        authorized.runsById.computeIfAbsent(runId, rid -> authorizationService.requireRunViewSnapshot(rid, user));
                    }
                }
                case "PROJECT" -> {
                    UUID projectId = AssistantContextRender.parseUuid(rawId);
                    if (projectId != null) {
                        // Autonomy is shared analytics. Its resolver loads the aggregate;
                        // generic project configuration still requires project access.
                        if (context.ui() == null || context.ui().screen() != AssistantScreen.AUTONOMY) {
                            authorized.projectsById.computeIfAbsent(
                                    projectId, pid -> projectAccess.requireProjectView(pid, user));
                        }
                    }
                }
                default -> {
                    // GATE / SKILL / SUBAGENT / FLOW / unknown -> no fetch.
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
            Map<UUID, GateView> gateByRun,
            Set<UUID> emittedProjectIds,
            ContextDedup dedup,
            ChatChange selection
    ) {
        for (RunView run : authorized.runsById.values()) {
            appendRunBlock(blocks, run, user, screen, budget, gateByRun, authorized, emittedProjectIds, dedup, selection);
        }
    }

    // Block order = budget priority: on a tight 48KB page_data budget, triage signals (AUDIT
    // failure-first, NODE_LOG, FLOW_NODES) must be appended before cosmetic lists (ARTIFACTS,
    // RUN_REPOSITORIES) — blocks at the tail are the first to be dropped.
    private void appendRunBlock(
            StringBuilder blocks,
            RunView run,
            User user,
            AssistantScreen screen,
            PageDataFence.Budget budget,
            Map<UUID, GateView> gateByRun,
            Authorized authorized,
            Set<UUID> emittedProjectIds,
            ContextDedup dedup,
            ChatChange selection
    ) {
        UUID runId = run.id();
        // Freshness gate: the dedup only suppresses EMISSION, so an unchanged run would still be
        // fully re-fetched every turn (wide audit scan, 256KB node log, flow-snapshot parse).
        // While the run row is unchanged and no staleness margin has been crossed, the whole
        // fetch chain is skipped — the previous turn's blocks are already in the session history.
        // The token must also key the screen (audit fetch is screen-shaped) and the audit count.
        long auditTotal = countAuditSafe(runId);
        String runFetchHash = ContextDedup.blockHash("RUN_FETCH", String.valueOf(runId),
                screen + "|" + auditTotal + "|" + runFreshnessToken(run)
                        + "|" + (selection == null ? "" : selection.selectedNodeId() + "|" + selection.selectedNodeExecutionId()));
        boolean skipRunFetch = dedup != null && dedup.shouldSkipRun(runFetchHash);

        PageDataFence.appendBlock(blocks, "RUN", String.valueOf(runId), runScalarsJson(run), budget, dedup);
        if (budget.exhausted()) {
            return;
        }

        // The gate lookup stays outside the skip: it is one cheap indexed query and the prompt's
        // working-context line must not degrade to gate=none for a paused run.
        try {
            runReads.findCurrentGateView(runId).ifPresent(gate -> {
                if (user.hasTeamRole(ru.hgd.sdlc.domain.auth.TeamRole.PRODUCT_OWNER)) {
                    authorizationService.requireGateRespondSnapshot(gate.id(), user);
                }
                gateByRun.put(runId, gate);
                PageDataFence.appendBlock(blocks, "GATE", String.valueOf(gate.id()), gateJson(gate), budget, dedup);
            });
        } catch (RuntimeException ex) {
            log.debug("assistant context: findCurrentGate failed for run {}: {}", runId, ex.toString());
        }
        if (budget.exhausted()) {
            return;
        }

        // Same for the project lookup: one cheap RBAC query, and it feeds the working-context
        // line's project name (the PROJECT block itself dedups when unchanged).
        try {
            Project project = projectAccess.requireProjectView(run.projectId(), user);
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

        // Explicit selection takes precedence and is emitted before bulky audit/history.
        boolean hasSelection = selection != null
                && (selection.selectedNodeId() != null || selection.selectedNodeExecutionId() != null);
        if (hasSelection) {
            appendSelectedNodeLog(blocks, run, selection, budget, null);
        }
        if (skipRunFetch) {
            return;
        }

        try {
            AuditPageView audit;
            String auditSelection = null;
            if (screen == AssistantScreen.AUDIT_RUNTIME) {
                audit = runReads.findAuditPage(runId, null, null, null, null, AUDIT_RUNTIME_LIMIT);
            } else if (screen == AssistantScreen.AUDIT_AGENT) {
                audit = runReads.findAuditPage(runId, null, null, "AGENT", null, AUDIT_LIMIT);
            } else {
                // Run screens: scan a wide window and keep failure events first, so the
                // triage signal is not pushed out by later transition/checkpoint noise.
                audit = runReads.findAuditPage(runId, null, null, null, null, AUDIT_SCAN_LIMIT);
                auditSelection = "failure-first";
            }
            PageDataFence.appendBlock(blocks, "AUDIT", String.valueOf(runId),
                    auditJson(audit, auditTotal, auditSelection), budget, dedup);
        } catch (RuntimeException ex) {
            log.debug("assistant context: findAuditEvents failed for run {}: {}", runId, ex.toString());
        }
        if (budget.exhausted()) {
            return;
        }

        List<NodeView> execs = null;
        try {
            // Newest bounded window: keeps the list at the cap AND the last-failure scan
            // (appendNodeLogBlock) aimed at recent executions, which is where failures are.
            execs = attempts.findRecentAttemptViews(runId, NODE_EXEC_LIST_CAP + 1);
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

        if (!hasSelection) appendNodeLogBlock(blocks, run, execs, budget, dedup);
        if (budget.exhausted()) {
            return;
        }

        try {
            String flowNodes = flowNodesJson(run);
            if (flowNodes != null) {
                PageDataFence.appendBlock(blocks, "FLOW_NODES", String.valueOf(runId), flowNodes, budget, dedup);
            }
        } catch (RuntimeException ex) {
            log.debug("assistant context: flow nodes render failed for run {}: {}", runId, ex.toString());
        }
        if (budget.exhausted()) {
            return;
        }

        try {
            List<ArtifactView> artifacts = runReads.findArtifactViews(runId);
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
            List<RepositoryView> repos = runReads.findRepositoryViews(runId);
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

        GateView gate = gateByRun.get(runId);
        if (gate != null) {
            try {
                String ask = AssistantContextRender.extractPayloadString(objectMapper, gate.payloadJson(), "user_instructions");
                if (ask != null && !ask.isBlank()) {
                    PageDataFence.appendBlock(blocks, "GATE_ASK", String.valueOf(gate.id()),
                            gateAskJson(ask), budget, dedup);
                }
            } catch (RuntimeException ex) {
                log.debug("assistant context: gate ask failed for run {}: {}", runId, ex.toString());
            }
            if (!budget.exhausted() && screen == AssistantScreen.HUMAN_GATE) {
                try {
                    PageDataFence.appendBlock(blocks, "GATE_CHANGES", String.valueOf(gate.id()),
                            gateChangesJson(workspace.findGateChanges(gate.id(), user)), budget, dedup);
                } catch (RuntimeException ex) {
                    log.debug("assistant context: gate changes failed for run {}: {}", runId, ex.toString());
                }
            }
        }

        // Record only a fully-completed chain (budget intact): a half-emitted run must be
        // re-fetched next turn instead of being withheld as "fresh".
        if (dedup != null && !budget.exhausted()) {
            dedup.recordRun(runFetchHash);
        }
    }

    // Cheap liveness token from the already-authorized run row: @Version resourceVersion
    // advances on every persisted mutation of the run.
    private static String runFreshnessToken(RunView run) {
        return run.status() + "|" + run.currentNodeId() + "|" + run.finishedAt()
                + "|" + run.acpProcessStatus() + "|" + run.resourceVersion();
    }

    private void appendSelectedNodeLog(StringBuilder blocks, RunView run, ChatChange selection,
            PageDataFence.Budget budget, ContextDedup dedup) {
        UUID executionId = AssistantContextRender.parseUuid(selection.selectedNodeExecutionId());
        NodeView execution = null;
        if (executionId != null) {
            // Never read an execution/log from a different run, even for forged client state.
            execution = attempts.findAttemptView(executionId, run.id()).orElse(null);
            if (execution != null && selection.selectedNodeId() != null
                    && !selection.selectedNodeId().equals(execution.nodeId())) execution = null;
        } else if (selection.selectedNodeExecutionId() == null && selection.selectedNodeId() != null) {
            execution = attempts.findLatestAttemptView(
                    run.id(), selection.selectedNodeId()).filter(e -> !Boolean.FALSE.equals(e.currentLine())).orElse(null);
        }
        if (execution == null) {
            PageDataFence.appendBlock(blocks, "NODE_SELECTION", run.id().toString(),
                    "{\"available\":false,\"reason\":\"SELECTED_ATTEMPT_UNAVAILABLE\"}", budget, dedup);
            return;
        }
        PageDataFence.appendBlock(blocks, "NODE_SELECTION", execution.id().toString(),
                nodeExecutionsJson(List.of(execution)), budget, dedup);
        String content = readNodeLogContent(run.id(), execution);
        PageDataFence.appendBlock(blocks, "NODE_LOG", execution.id().toString(),
                nodeLogJson(content, execution, "selected"), budget, dedup);
    }

    /**
     * NODE_LOG target: the last FAILED non-ai node wins — after a failure the run's
     * currentNodeId has already moved on (failure transition/terminal), so the old
     * currentNodeId lookup points past the node that actually failed. Fallback for
     * non-failure states (e.g. a pause on a gate) keeps the currentNodeId behavior.
     */
    private void appendNodeLogBlock(
            StringBuilder blocks, RunView run, List<NodeView> execs,
            PageDataFence.Budget budget, ContextDedup dedup
    ) {
        UUID runId = run.id();
        NodeView failedExec = null;
        if (execs != null) {
            for (int i = execs.size() - 1; i >= 0; i--) {
                NodeView e = execs.get(i);
                if (e != null && !Boolean.FALSE.equals(e.currentLine()) && e.status() == NodeExecutionStatus.FAILED
                        && (e.nodeKind() == null || !"ai".equalsIgnoreCase(e.nodeKind()))) {
                    failedExec = e;
                    break;
                }
            }
        }
        if (failedExec != null) {
            String content = readNodeLogContent(runId, failedExec);
            if (content != null && !content.isBlank()) {
                PageDataFence.appendBlock(blocks, "NODE_LOG", String.valueOf(failedExec.id()),
                        nodeLogJson(content, failedExec, "last_failed_current_line"), budget, dedup);
            }
            return;
        }
        String currentNodeId = run.currentNodeId();
        if (currentNodeId == null || currentNodeId.isBlank()) {
            return;
        }
        try {
            attempts.findLatestAttemptView(runId, currentNodeId)
                    .filter(e -> !Boolean.FALSE.equals(e.currentLine()))
                    .ifPresent(nodeExec -> {
                        String content = readNodeLogContent(runId, nodeExec);
                        if (content != null && !content.isBlank()) {
                            PageDataFence.appendBlock(blocks, "NODE_LOG", String.valueOf(nodeExec.id()),
                                    nodeLogJson(content, nodeExec, "current_node"), budget, dedup);
                        }
                    });
        } catch (RuntimeException ex) {
            log.debug("assistant context: currentNode log lookup failed for run {}: {}", runId, ex.toString());
        }
    }

    private String readNodeLogContent(UUID runId, NodeView nodeExec) {
        try {
            NodeLogResult result = workspace.findNodeLog(runId, nodeExec.id(), 0L);
            return result.content();
        } catch (RuntimeException ex) {
            log.debug("assistant context: readNodeLog failed for run {} node {}: {}",
                    runId, nodeExec.id(), ex.toString());
            return null;
        }
    }

    // -------------------- JSON body producers (safe scalars only) --------------------

    private String runScalarsJson(RunView run) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", run.id() == null ? null : run.id().toString());
        m.put("status", run.status() == null ? null : run.status().name());
        m.put("debugMode", run.debugMode());
        m.put("currentNodeId", run.currentNodeId());
        m.put("flowCanonicalName", run.flowCanonicalName());
        m.put("projectId", run.projectId() == null ? null : run.projectId().toString());
        m.put("featureRequest", redactedTextField(run.featureRequest()));
        m.put("aiSessionMode", run.aiSessionMode() == null ? null : run.aiSessionMode().apiValue());
        m.put("targetBranch", run.targetBranch());
        m.put("workBranch", run.workBranch());
        m.put("createdAt", run.createdAt() == null ? null : run.createdAt().toString());
        m.put("startedAt", run.startedAt() == null ? null : run.startedAt().toString());
        m.put("finishedAt", run.finishedAt() == null ? null : run.finishedAt().toString());
        m.put("publishMode", run.publishMode() == null ? null : run.publishMode().name());
        m.put("acpProcessStatus", run.acpProcessStatus() == null ? null : run.acpProcessStatus().name());
        m.put("acpProcessCommand", redactedTextField(run.acpProcessCommand()));
        m.put("acpProcessPid", run.acpProcessPid());
        m.put("errorCode", run.errorCode());
        m.put("errorMessage", redactedTextField(run.errorMessage()));
        m.put("clearedAt", run.clearedAt() == null ? null : run.clearedAt().toString());
        return toJson(m);
    }

    /** Redact + head-cap a free-text Run-Info field (null-safe). */
    private String redactedTextField(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return AssistantContextRender.redactCapped(raw, RUN_TEXT_FIELD_MAX_CHARS);
    }

    private String gateJson(GateView gate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", gate.id() == null ? null : gate.id().toString());
        m.put("status", gate.status() == null ? null : gate.status().name());
        m.put("gateKind", gate.gateKind() == null ? null : gate.gateKind().name());
        m.put("nodeId", gate.nodeId());
        m.put("assigneeRole", gate.assigneeRole());
        m.put("openedAt", gate.openedAt() == null ? null : gate.openedAt().toString());
        return toJson(m);
    }

    public String projectJson(Project project) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", project.getId() == null ? null : project.getId().toString());
        m.put("name", project.getName());
        m.put("status", project.getStatus() == null ? null : project.getStatus().name());
        return toJson(m);
    }

    private String auditJson(AuditPageView audit, long auditTotal, String selection) {
        List<AuditView> fetched = audit == null ? null : audit.events();
        List<AuditView> selected = selection == null ? fetched : selectFailureFirst(fetched, AUDIT_LIMIT);
        List<Map<String, Object>> events = new ArrayList<>();
        if (selected != null) {
            for (AuditView e : selected) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("sequenceNo", e.sequenceNo());
                m.put("eventType", e.eventType());
                m.put("eventTime", e.eventTime() == null ? null : e.eventTime().toString());
                m.put("actorType", e.actorType() == null ? null : e.actorType().name());
                m.put("actorId", e.actorId());
                m.put("nodeExecutionId", e.nodeExecutionId() == null ? null : e.nodeExecutionId().toString());
                m.put("gateId", e.gateId() == null ? null : e.gateId().toString());
                String payload = redactedPayload(e.payloadJson());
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
        if (selection != null) {
            root.put("selection", selection);
            root.put("scanned", fetched == null ? 0 : fetched.size());
        }
        root.put("events", events);
        return toJson(root);
    }

    /** Failure events first (newest-first within each group), then newest filler up to the limit. */
    private static List<AuditView> selectFailureFirst(List<AuditView> events, int limit) {
        if (events == null || events.size() <= limit) {
            return events;
        }
        List<AuditView> out = new ArrayList<>();
        List<AuditView> rest = new ArrayList<>();
        for (AuditView e : events) {
            if (isFailureEvent(e)) {
                out.add(e);
            } else {
                rest.add(e);
            }
        }
        if (out.size() > limit) {
            return out.subList(0, limit);
        }
        for (AuditView e : rest) {
            if (out.size() >= limit) {
                break;
            }
            out.add(e);
        }
        return out;
    }

    private static boolean isFailureEvent(AuditView e) {
        String t = e == null ? null : e.eventType();
        if (t == null) {
            return false;
        }
        return t.endsWith("_failed") || t.endsWith("_crashed") || t.endsWith("_exhausted") || t.endsWith("_not_found");
    }

    private long countAuditSafe(UUID runId) {
        try {
            return runReads.countAuditEvents(runId);
        } catch (RuntimeException ex) {
            return -1L;
        }
    }

    private String nodeExecutionsJson(List<NodeView> executions) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (executions != null) {
            for (NodeView e : executions) {
                if (e == null || items.size() >= NODE_EXEC_LIST_CAP) {
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("nodeExecutionId", e.id());
                m.put("currentLine", e.currentLine());
                m.put("nodeId", e.nodeId());
                m.put("nodeKind", e.nodeKind());
                m.put("attemptNo", e.attemptNo());
                m.put("status", e.status() == null ? null : e.status().name());
                m.put("startedAt", e.startedAt() == null ? null : e.startedAt().toString());
                m.put("finishedAt", e.finishedAt() == null ? null : e.finishedAt().toString());
                m.put("durationMs", durationMs(e));
                m.put("errorCode", e.errorCode());
                putSmallTextField(m, "errorMessage", e.errorMessage());
                putSmallTextField(m, "stepSummary", e.stepSummaryJson());
                putSmallTextField(m, "agentSessionId", e.agentSessionId());
                putSmallTextField(m, "effectiveModel", e.effectiveModel());
                items.add(m);
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        // The fetch window is CAP+1 rows: one extra row is the only signal needed to tell
        // "exactly CAP executions" from "more than CAP".
        root.put("truncated", executions != null && executions.size() > NODE_EXEC_LIST_CAP);
        root.put("nodes", items);
        return toJson(root);
    }

    private static long durationMs(NodeView e) {
        if (e == null || e.startedAt() == null || e.finishedAt() == null) {
            return -1L;
        }
        return Duration.between(e.startedAt(), e.finishedAt()).toMillis();
    }

    /** Compact redacted node field: null/blank keys are omitted, never null-valued. */
    private void putSmallTextField(Map<String, Object> m, String key, String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        m.put(key, AssistantContextRender.redactCapped(raw, NODE_FIELD_MAX_CHARS));
    }

    private String artifactsJson(List<ArtifactView> artifacts) {
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        if (artifacts != null) {
            for (ArtifactView a : artifacts) {
                if (a == null || n >= ARTIFACT_LIST_CAP) {
                    n++;
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("artifactKey", a.artifactKey());
                m.put("nodeId", a.nodeId());
                m.put("path", a.path());
                m.put("scope", a.scope() == null ? null : a.scope().name());
                m.put("kind", a.kind() == null ? null : a.kind().name());
                m.put("sizeBytes", a.sizeBytes());
                m.put("versionNo", a.versionNo());
                m.put("createdAt", a.createdAt() == null ? null : a.createdAt().toString());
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

    private String runRepositoriesJson(List<RepositoryView> repos) {
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        if (repos != null) {
            for (RepositoryView r : repos) {
                if (r == null || n >= RUN_REPO_CAP) {
                    n++;
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("alias", r.alias());
                m.put("targetBranch", r.targetBranch());
                m.put("workBranch", r.workBranch());
                m.put("publishStatus", r.publishStatus() == null ? null : r.publishStatus().name());
                m.put("pushStatus", r.pushStatus() == null ? null : r.pushStatus().name());
                m.put("prStatus", r.prStatus() == null ? null : r.prStatus().name());
                m.put("publishCommitSha", r.publishCommitSha());
                m.put("prUrl", r.prUrl());
                m.put("prNumber", r.prNumber());
                items.add(m);
                n++;
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("repositories", items);
        return toJson(root);
    }

    /**
     * Compact structural render of the run's flow snapshot: node ids/kinds plus the
     * error-relevant config (retry_policy, produced/expected paths, handlers,
     * execution_context, refs). Prose fields (instruction/description) are dropped.
     */
    private String flowNodesJson(RunView run) {
        String snapshot = run.flowSnapshotJson();
        if (snapshot == null || snapshot.isBlank()) {
            return null;
        }
        FlowModel flow;
        try {
            flow = objectMapper.readValue(snapshot, FlowModel.class);
        } catch (IOException ex) {
            log.debug("assistant context: flow snapshot parse failed for run {}: {}", run.id(), ex.toString());
            return null;
        }
        List<NodeModel> nodes = flow.getNodes();
        List<Map<String, Object>> items = new ArrayList<>();
        if (nodes != null) {
            for (NodeModel node : nodes) {
                if (node == null || items.size() >= FLOW_NODES_CAP) {
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", node.getId());
                m.put("kind", node.getNodeKind() != null ? node.getNodeKind() : node.getType());
                if (node.getTitle() != null && !node.getTitle().isBlank()) {
                    m.put("title", AssistantContextRender.capHead(node.getTitle(), FLOW_TITLE_MAX_CHARS));
                }
                putSmallTextField(m, "model", node.getModel());
                if (node.getRoutingType() != null && !node.getRoutingType().isBlank()) {
                    m.put("routingType", node.getRoutingType());
                }
                JsonNode onErrors = node.getRetryPolicy() == null ? null : node.getRetryPolicy().get("on_errors");
                if (onErrors != null && onErrors.isArray() && !onErrors.isEmpty()) {
                    m.put("retryOnErrors", onErrors);
                }
                List<Map<String, Object>> produced = pathRequirementsJson(node.getProducedArtifacts());
                if (!produced.isEmpty()) {
                    m.put("produced", produced);
                }
                List<Map<String, Object>> expected = pathRequirementsJson(node.getExpectedMutations());
                if (!expected.isEmpty()) {
                    m.put("expectedMutations", expected);
                }
                List<Map<String, Object>> execContext = executionContextJson(node.getExecutionContext());
                if (!execContext.isEmpty()) {
                    m.put("executionContext", execContext);
                }
                Map<String, Object> handlers = handlersJson(node.getHandlers());
                if (!handlers.isEmpty()) {
                    m.put("handlers", handlers);
                }
                if (node.getCommandEngine() != null && !node.getCommandEngine().isBlank()) {
                    m.put("commandEngine", node.getCommandEngine());
                }
                if (node.getSuccessExitCodes() != null && !node.getSuccessExitCodes().isEmpty()) {
                    m.put("successExitCodes", node.getSuccessExitCodes());
                }
                putRefList(m, "skillRefs", node.getSkillRefs());
                putRefList(m, "subagentRefs", node.getSubagentRefs());
                putRefList(m, "mcpRefs", node.getMcpRefs());
                items.add(m);
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("codingAgent", flow.getCodingAgent());
        root.put("startNodeId", flow.getStartNodeId());
        root.put("failureNodeId", flow.getFailureNodeId());
        root.put("multirepository", flow.isMultirepositoryEnabled());
        root.put("truncated", nodes != null && nodes.size() > FLOW_NODES_CAP);
        root.put("nodes", items);
        return toJson(root);
    }

    private List<Map<String, Object>> pathRequirementsJson(List<PathRequirement> requirements) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (requirements == null) {
            return items;
        }
        for (PathRequirement r : requirements) {
            if (r == null || r.getPath() == null || items.size() >= FLOW_LIST_CAP) {
                continue;
            }
            items.add(requirementJson(null, r.getPath(), r.getScope(), r.getRequired(), r.getNodeId()));
        }
        return items;
    }

    private List<Map<String, Object>> executionContextJson(List<ExecutionContextEntry> entries) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (entries == null) {
            return items;
        }
        for (ExecutionContextEntry e : entries) {
            if (e == null || e.getPath() == null || items.size() >= FLOW_LIST_CAP) {
                continue;
            }
            items.add(requirementJson(e.getType(), e.getPath(), e.getScope(), e.getRequired(), e.getNodeId()));
        }
        return items;
    }

    private static Map<String, Object> requirementJson(
            String type, String path, String scope, Boolean required, String nodeId) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (type != null) {
            m.put("type", type);
        }
        m.put("path", path);
        if (scope != null) {
            m.put("scope", scope);
        }
        if (required != null) {
            m.put("required", required);
        }
        if (nodeId != null) {
            m.put("nodeId", nodeId);
        }
        return m;
    }

    private Map<String, Object> handlersJson(Map<String, HandlerConfig> handlers) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (handlers == null) {
            return out;
        }
        for (Map.Entry<String, HandlerConfig> en : handlers.entrySet()) {
            HandlerConfig h = en.getValue();
            if (en.getKey() == null || h == null) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            if (h.getTransition() != null && !h.getTransition().isBlank()) {
                m.put("transition", h.getTransition());
            }
            if (h.getMaxLoopCount() != null) {
                m.put("maxLoopCount", h.getMaxLoopCount());
            }
            if (h.getSessionPolicy() != null && !h.getSessionPolicy().isBlank()) {
                m.put("sessionPolicy", h.getSessionPolicy());
            }
            if (h.getKeepChanges() != null) {
                m.put("keepChanges", h.getKeepChanges());
            }
            if (!m.isEmpty()) {
                out.put(en.getKey(), m);
            }
        }
        return out;
    }

    private void putRefList(Map<String, Object> m, String key, List<String> refs) {
        if (refs == null || refs.isEmpty()) {
            return;
        }
        m.put(key, refs.size() > FLOW_LIST_CAP ? refs.subList(0, FLOW_LIST_CAP) : refs);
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

    /** Node-log content: redact, then tail-cap (min last 200 lines, last 16 KiB). */
    private String nodeLogJson(String rawContent, NodeView execution, String selection) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("nodeExecutionId", execution.id());
        m.put("nodeId", execution.nodeId());
        m.put("attemptNo", execution.attemptNo());
        m.put("currentLine", execution.currentLine());
        m.put("selection", selection);
        m.put("available", rawContent != null);
        m.put("content", AssistantContextRender.tailOf(
                SecretRedactor.redact(rawContent), NODE_LOG_MAX_LINES, NODE_LOG_MAX_BYTES));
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
        final Map<UUID, RunView> runsById = new LinkedHashMap<>();
        final Map<UUID, Project> projectsById = new LinkedHashMap<>();

        public RunView firstRun() {
            return runsById.values().stream().findFirst().orElse(null);
        }

        public Map<UUID, Project> projectsById() {
            return projectsById;
        }

        public Map<UUID, RunView> runsById() {
            return runsById;
        }
    }
}
