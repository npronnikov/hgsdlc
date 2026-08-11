package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.auth.port.in.UserManagementQueryUseCase;
import ru.hgd.sdlc.application.auth.result.UserResult;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.port.in.BenchmarkQueryUseCase;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillQueryUseCase;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentQueryUseCase;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.application.dashboard.OverviewService;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.service.RuntimeQueryService;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.port.in.ProjectAutonomyQueryUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;
import ru.hgd.sdlc.application.project.query.GetProjectAutonomyQuery;
import ru.hgd.sdlc.application.project.query.GetProjectQuery;
import ru.hgd.sdlc.application.project.result.ProjectAutonomyResult;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.project.result.ProjectRepositoryResult;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.team.TeamService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.benchmark.BenchmarkCaseEntity;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.team.Team;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Screen-keyed page-context resolver for the in-app assistant.
 *
 * <p>While {@link AssistantPromptBuilder} owns the RUN/PROJECT entity_id path
 * (run scalars + gate + audit + node-log + their enrichments), THIS service
 * resolves the page content for screens that are NOT run-centric: catalog
 * lists, catalog editors, dashboards, queues, the launch composer, project
 * analytics/settings, and admin surfaces.
 *
 * <p>It returns a flat list of {@link ContextBlock} — each a (source, id, jsonBody)
 * triple. The builder fences every block as {@code <page_data>} through
 * {@code appendBlock}, so the per-block 24 KiB ceiling, the 48 KiB total budget,
 * SecretRedactor-on-free-text, and per-session dedup all apply uniformly. This
 * service does its OWN RBAC before any fetch (matching the builder's
 * authorize-before-fetch invariant) and applies per-screen item caps + field
 * allowlists so only the safe, visible summary ever reaches the body.
 *
 * <p>Every handler is defensive: a fetch failure for one screen logs at debug
 * level and yields an empty list — it never aborts the whole prompt.
 */
@Slf4j
@Service
public class AssistantPageContextService {

    // ---- item / field caps (the 24 KiB per-block + 48 KiB total are the builder's backstop) ----
    private static final int LIST_CAP = 20;
    private static final int GATE_INBOX_CAP = 15;
    private static final int BENCHMARK_CAP = 15;
    private static final int SCHEDULE_CAP = 20;
    private static final int USERS_TEAMS_CAP = 20;
    private static final int USERS_USERS_CAP = 30;
    private static final int AUTONOMY_FLOWS_CAP = 10;
    private static final int DESC_CAP = 200;
    private static final int REPO_URL_CAP = 80;
    private static final int TAGS_CAP = 5;
    private static final int TEMPLATE_CAP = 2048;
    private static final int RULES_BOOTSTRAP_CAP = 8192;
    private static final int GENERATED_RULES_CAP = 4096;
    private static final int CONTENT_CAP = 16 * 1024;       // flow_yaml / skill markdown / subagent definition
    private static final int INSTRUCTION_CAP = 240;
    private static final int LAST_ERROR_CAP = 512;

    private final AuthorizationService authorizationService;
    private final RuntimeQueryService runtimeQueryService;
    private final OverviewQueryUseCase overviewQueryUseCase;
    private final FlowQueryUseCase flowQueryUseCase;
    private final SkillQueryUseCase skillQueryUseCase;
    private final SubagentQueryUseCase subagentQueryUseCase;
    private final BenchmarkQueryUseCase benchmarkQueryUseCase;
    private final PublicationQueryUseCase publicationQueryUseCase;
    private final ProjectAutonomyQueryUseCase projectAutonomyQueryUseCase;
    private final ProjectQueryUseCase projectQueryUseCase;
    private final ProjectPublicationTemplateService projectPublicationTemplateService;
    private final RepositoryRulesBootstrapSection repositoryRulesBootstrapSection;
    private final SettingsQueryUseCase settingsQueryUseCase;
    private final ExecutionQueryUseCase executionQueryUseCase;
    private final TeamService teamService;
    private final UserManagementQueryUseCase userManagementQueryUseCase;
    private final ObjectMapper objectMapper;

    public AssistantPageContextService(
            AuthorizationService authorizationService,
            RuntimeQueryService runtimeQueryService,
            OverviewQueryUseCase overviewQueryUseCase,
            FlowQueryUseCase flowQueryUseCase,
            SkillQueryUseCase skillQueryUseCase,
            SubagentQueryUseCase subagentQueryUseCase,
            BenchmarkQueryUseCase benchmarkQueryUseCase,
            PublicationQueryUseCase publicationQueryUseCase,
            ProjectAutonomyQueryUseCase projectAutonomyQueryUseCase,
            ProjectQueryUseCase projectQueryUseCase,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            RepositoryRulesBootstrapSection repositoryRulesBootstrapSection,
            SettingsQueryUseCase settingsQueryUseCase,
            ExecutionQueryUseCase executionQueryUseCase,
            TeamService teamService,
            UserManagementQueryUseCase userManagementQueryUseCase,
            ObjectMapper objectMapper
    ) {
        this.authorizationService = authorizationService;
        this.runtimeQueryService = runtimeQueryService;
        this.overviewQueryUseCase = overviewQueryUseCase;
        this.flowQueryUseCase = flowQueryUseCase;
        this.skillQueryUseCase = skillQueryUseCase;
        this.subagentQueryUseCase = subagentQueryUseCase;
        this.benchmarkQueryUseCase = benchmarkQueryUseCase;
        this.publicationQueryUseCase = publicationQueryUseCase;
        this.projectAutonomyQueryUseCase = projectAutonomyQueryUseCase;
        this.projectQueryUseCase = projectQueryUseCase;
        this.projectPublicationTemplateService = projectPublicationTemplateService;
        this.repositoryRulesBootstrapSection = repositoryRulesBootstrapSection;
        this.settingsQueryUseCase = settingsQueryUseCase;
        this.executionQueryUseCase = executionQueryUseCase;
        this.teamService = teamService;
        this.userManagementQueryUseCase = userManagementQueryUseCase;
        this.objectMapper = objectMapper;
    }

    /** A single page_data block the builder will fence + cap + dedup. */
    public record ContextBlock(String source, String id, String body) {}

    /**
     * Resolve all page_data blocks for the current screen. Returns an empty
     * list for run-centric / unknown screens (those are the builder's job or
     * carry no list content).
     */
    public List<ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        if (screen == null || context == null || user == null || screen == AssistantScreen.UNKNOWN) {
            return List.of();
        }
        try {
            return switch (screen) {
                case OVERVIEW -> overview(user);
                case PROJECTS -> projectsList(user);
                case FLOWS -> flowsList();
                case SKILLS -> skillsList();
                case SUBAGENTS -> subagentsList();
                case SKILL_EDITOR -> skillEditor(context, user);
                case SUBAGENT_EDITOR -> subagentEditor(context, user);
                case FLOW_EDITOR -> flowEditor(context, user);
                case BENCHMARK -> benchmarkList(user);
                case BENCHMARK_LAB -> benchmarkLab(context, user);
                case REQUESTS -> requests(user);
                case SCHEDULE -> scheduleList(user);
                case GATES_INBOX -> gatesInbox(user);
                case PRODUCT_PIPELINE, RUN_LAUNCH -> launchComposer(user);
                case AUTONOMY -> autonomy(context, user);
                case PROJECT_SETTINGS -> projectSettings(context, user);
                case SETTINGS -> settings(user);
                case USERS -> users(user);
                default -> List.of();
            };
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: resolve failed for screen {}: {}", screen, ex.toString());
            return List.of();
        }
    }

    // -------------------- dashboard --------------------

    private List<ContextBlock> overview(User user) {
        OverviewService.OverviewData data = overviewQueryUseCase.getOverview(user);
        Map<String, Object> root = new LinkedHashMap<>();
        OverviewService.Metrics m = data.metrics();
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("activeRuns", m.activeRuns());
        metrics.put("waitingGates", m.waitingGates());
        metrics.put("awaitingDecisionGates", m.awaitingDecisionGates());
        metrics.put("publishedFlows", m.publishedFlows());
        metrics.put("draftFlows", m.draftFlows());
        metrics.put("auditEvents24h", m.auditEvents24h());
        metrics.put("failedRuns24h", m.failedRuns24h());
        metrics.put("medianGateWaitMinutes", m.medianGateWaitMinutes());
        metrics.put("oldestAwaitingDecisionGateMinutes", m.oldestAwaitingDecisionGateMinutes());
        root.put("metrics", metrics);
        OverviewService.Health h = data.health();
        if (h != null) {
            Map<String, Object> health = new LinkedHashMap<>();
            health.put("status", h.status());
            health.put("reason", redact(h.reason()));
            health.put("observedAt", h.observedAt() == null ? null : h.observedAt().toString());
            root.put("health", health);
        }
        if (data.recentRuns() != null) {
            List<Map<String, Object>> runs = new ArrayList<>();
            for (OverviewService.RecentRunItem r : data.recentRuns()) {
                Map<String, Object> rm = new LinkedHashMap<>();
                rm.put("runId", r.runId() == null ? null : r.runId().toString());
                rm.put("project", r.project());
                rm.put("flow", r.flow());
                rm.put("status", r.status());
                rm.put("createdAt", r.createdAt() == null ? null : r.createdAt().toString());
                runs.add(rm);
            }
            root.put("recentRuns", runs);
        }
        if (data.gateInbox() != null) {
            List<Map<String, Object>> gates = new ArrayList<>();
            for (OverviewService.GateInboxItem g : data.gateInbox()) {
                Map<String, Object> gm = new LinkedHashMap<>();
                gm.put("gateId", g.gateId() == null ? null : g.gateId().toString());
                gm.put("runId", g.runId() == null ? null : g.runId().toString());
                gm.put("title", g.title());
                gm.put("gateKind", g.gateKind());
                gm.put("status", g.status());
                gm.put("role", g.role());
                gm.put("openedAt", g.openedAt() == null ? null : g.openedAt().toString());
                gates.add(gm);
            }
            root.put("gateInbox", gates);
        }
        return List.of(new ContextBlock("OVERVIEW", "overview", json(root)));
    }

    // -------------------- catalog lists --------------------

    private List<ContextBlock> projectsList(User user) {
        // listAccessibleProjects is the user-scoped path the REST list uses (NOT the global ProjectQueryUseCase.list).
        List<Project> projects = authorizationService.listAccessibleProjects(user);
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        for (Project p : projects) {
            if (p == null || n >= LIST_CAP) {
                n++;
                continue;
            }
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("id", p.getId() == null ? null : p.getId().toString());
            pm.put("name", p.getName());
            pm.put("status", p.getStatus() == null ? null : p.getStatus().name());
            pm.put("description", redact(capHead(p.getDescription(), DESC_CAP)));
            pm.put("teamId", p.getTeamId() == null ? null : p.getTeamId().toString());
            pm.put("scmProviderId", p.getScmProviderId() == null ? null : p.getScmProviderId().toString());
            items.add(pm);
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > LIST_CAP);
        root.put("projects", items);
        return List.of(new ContextBlock("PROJECTS_LIST", "projects", json(root)));
    }

    private List<ContextBlock> flowsList() {
        List<FlowVersion> flows = flowQueryUseCase.listLatest();
        Map<String, Object> root = listRoot(flows, LIST_CAP);
        return List.of(new ContextBlock("FLOWS_LIST", "flows", json(root)));
    }

    private List<ContextBlock> skillsList() {
        List<Map<String, Object>> items = new ArrayList<>();
        var all = skillQueryUseCase.listLatest();
        int n = 0;
        for (var s : all) {
            if (s == null) continue;
            SkillVersion v = s.value();
            if (v == null || n >= LIST_CAP) { n++; continue; }
            items.add(catalogSummary(
                    v.getSkillId(), v.getCanonicalName(), v.getVersion(), v.getName(),
                    v.getDescription(), codingAgent(v.getCodingAgent()), v.getScope(),
                    v.getSkillKind(), v.getStatus() == null ? null : v.getStatus().name(),
                    v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name(), v.getTags()));
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > LIST_CAP);
        root.put("skills", items);
        return List.of(new ContextBlock("SKILLS_LIST", "skills", json(root)));
    }

    private List<ContextBlock> subagentsList() {
        List<Map<String, Object>> items = new ArrayList<>();
        var all = subagentQueryUseCase.listLatest();
        int n = 0;
        for (var s : all) {
            if (s == null) continue;
            SubagentVersion v = s.value();
            if (v == null || n >= LIST_CAP) { n++; continue; }
            items.add(catalogSummary(
                    v.getSubagentId(), v.getCanonicalName(), v.getVersion(), v.getName(),
                    v.getDescription(), codingAgent(v.getCodingAgent()), v.getScope(),
                    null,
                    v.getStatus() == null ? null : v.getStatus().name(),
                    v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name(), v.getTags()));
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > LIST_CAP);
        root.put("subagents", items);
        return List.of(new ContextBlock("SUBAGENTS_LIST", "subagents", json(root)));
    }

    private Map<String, Object> listRoot(List<FlowVersion> flows, int cap) {
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        for (FlowVersion v : flows) {
            if (v == null || n >= cap) { n++; continue; }
            Map<String, Object> fm = new LinkedHashMap<>();
            fm.put("flowId", v.getFlowId());
            fm.put("canonicalName", v.getCanonicalName());
            fm.put("version", v.getVersion());
            fm.put("title", v.getTitle());
            fm.put("description", redact(capHead(v.getDescription(), DESC_CAP)));
            fm.put("status", v.getStatus() == null ? null : v.getStatus().name());
            fm.put("lifecycleStatus", v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name());
            fm.put("codingAgent", v.getCodingAgent());
            fm.put("scope", v.getScope());
            fm.put("flowKind", v.getFlowKind());
            fm.put("riskLevel", v.getRiskLevel());
            fm.put("teamCode", v.getTeamCode());
            fm.put("tags", capTags(v.getTags()));
            items.add(fm);
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > cap);
        root.put("flows", items);
        return root;
    }

    private Map<String, Object> catalogSummary(String id, String canonical, String version, String name,
                                               String description, String codingAgent, String scope, String kind,
                                               String status, String lifecycleStatus, List<String> tags) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("canonicalName", canonical);
        m.put("version", version);
        m.put("name", name);
        m.put("description", redact(capHead(description, DESC_CAP)));
        m.put("codingAgent", codingAgent);
        m.put("scope", scope);
        if (kind != null) {
            m.put("kind", kind);
        }
        m.put("status", status);
        m.put("lifecycleStatus", lifecycleStatus);
        m.put("tags", capTags(tags));
        return m;
    }

    // -------------------- catalog editors (entity blocks) --------------------

    private List<ContextBlock> flowEditor(ChatContext context, User user) {
        String flowId = firstEntityId(context, "FLOW");
        if (flowId == null) {
            return List.of();
        }
        authorizationService.requireCatalogView(user);
        FlowVersion v = flowQueryUseCase.getLatest(flowId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("flowId", v.getFlowId());
        m.put("canonicalName", v.getCanonicalName());
        m.put("version", v.getVersion());
        m.put("title", v.getTitle());
        m.put("description", redact(capHead(v.getDescription(), 1000)));
        m.put("status", v.getStatus() == null ? null : v.getStatus().name());
        m.put("lifecycleStatus", v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name());
        m.put("publicationStatus", v.getPublicationStatus() == null ? null : v.getPublicationStatus().name());
        m.put("codingAgent", v.getCodingAgent());
        m.put("scope", v.getScope());
        m.put("flowKind", v.getFlowKind());
        m.put("riskLevel", v.getRiskLevel());
        m.put("startNodeId", v.getStartNodeId());
        m.put("tags", capTags(v.getTags()));
        m.put("flowYaml", redact(tailOf(v.getFlowYaml(), CONTENT_CAP)));
        return List.of(new ContextBlock("FLOW", flowId, json(m)));
    }

    private List<ContextBlock> skillEditor(ChatContext context, User user) {
        String skillId = firstEntityId(context, "SKILL");
        if (skillId == null) {
            return List.of();
        }
        authorizationService.requireCatalogView(user);
        SkillVersion v = skillQueryUseCase.getLatest(skillId).value();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("skillId", v.getSkillId());
        m.put("canonicalName", v.getCanonicalName());
        m.put("version", v.getVersion());
        m.put("name", v.getName());
        m.put("description", redact(capHead(v.getDescription(), 1000)));
        m.put("codingAgent", codingAgent(v.getCodingAgent()));
        m.put("scope", v.getScope());
        m.put("skillKind", v.getSkillKind());
        m.put("status", v.getStatus() == null ? null : v.getStatus().name());
        m.put("lifecycleStatus", v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name());
        m.put("tags", capTags(v.getTags()));
        m.put("skillMarkdown", redact(tailOf(v.getSkillMarkdown(), CONTENT_CAP)));
        return List.of(new ContextBlock("SKILL", skillId, json(m)));
    }

    private List<ContextBlock> subagentEditor(ChatContext context, User user) {
        String subagentId = firstEntityId(context, "SUBAGENT");
        if (subagentId == null) {
            return List.of();
        }
        authorizationService.requireCatalogView(user);
        SubagentVersion v = subagentQueryUseCase.getLatest(subagentId).value();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("subagentId", v.getSubagentId());
        m.put("canonicalName", v.getCanonicalName());
        m.put("version", v.getVersion());
        m.put("name", v.getName());
        m.put("description", redact(capHead(v.getDescription(), 1000)));
        m.put("codingAgent", codingAgent(v.getCodingAgent()));
        m.put("scope", v.getScope());
        m.put("status", v.getStatus() == null ? null : v.getStatus().name());
        m.put("lifecycleStatus", v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name());
        m.put("tags", capTags(v.getTags()));
        m.put("definitionContent", redact(tailOf(v.getDefinitionContent(), CONTENT_CAP)));
        return List.of(new ContextBlock("SUBAGENT", subagentId, json(m)));
    }

    // -------------------- benchmark --------------------

    private List<ContextBlock> benchmarkList(User user) {
        if (!authorizationService.isPlatformOperator(user)) {
            return List.of();
        }
        List<BenchmarkCaseEntity> cases = benchmarkQueryUseCase.listCases();
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        for (BenchmarkCaseEntity c : cases) {
            if (c == null || n >= BENCHMARK_CAP) { n++; continue; }
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("id", c.getId() == null ? null : c.getId().toString());
            cm.put("name", c.getName());
            cm.put("projectId", c.getProjectId() == null ? null : c.getProjectId().toString());
            cm.put("artifactType", c.getArtifactType());
            cm.put("artifactId", c.getArtifactId());
            cm.put("artifactBType", c.getArtifactBType());
            cm.put("artifactBId", c.getArtifactBId());
            cm.put("createdBy", c.getCreatedBy());
            cm.put("createdAt", c.getCreatedAt() == null ? null : c.getCreatedAt().toString());
            items.add(cm);
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > BENCHMARK_CAP);
        root.put("cases", items);
        return List.of(new ContextBlock("BENCHMARK_LIST", "benchmark", json(root)));
    }

    private List<ContextBlock> benchmarkLab(ChatContext context, User user) {
        if (!authorizationService.isPlatformOperator(user)) {
            return List.of();
        }
        String idStr = firstEntityId(context, "BENCHMARK_CASE");
        UUID caseId = parseUuid(idStr);
        if (caseId == null) {
            return List.of();
        }
        BenchmarkCaseEntity theCase = benchmarkQueryUseCase.listCases().stream()
                .filter(c -> c != null && caseId.equals(c.getId()))
                .findFirst().orElse(null);
        if (theCase == null) {
            return List.of();
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", caseId.toString());
        root.put("name", theCase.getName());
        root.put("instruction", redact(capHead(theCase.getInstruction(), 1000)));
        root.put("projectId", theCase.getProjectId() == null ? null : theCase.getProjectId().toString());
        root.put("artifactA", theCase.getArtifactType() + ":" + theCase.getArtifactId());
        root.put("artifactB", theCase.getArtifactBType() + ":" + theCase.getArtifactBId());
        List<Map<String, Object>> runs = new ArrayList<>();
        List<BenchmarkRunEntity> allRuns;
        try {
            allRuns = benchmarkQueryUseCase.listRunsByCase(caseId);
        } catch (RuntimeException ex) {
            allRuns = List.of();
        }
        int n = 0;
        for (BenchmarkRunEntity r : allRuns) {
            if (r == null || n >= 5) { n++; continue; }
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("id", r.getId() == null ? null : r.getId().toString());
            rm.put("status", r.getStatus() == null ? null : r.getStatus().name());
            rm.put("humanVerdict", r.getHumanVerdict() == null ? null : r.getHumanVerdict().name());
            rm.put("codingAgent", r.getCodingAgent());
            rm.put("createdAt", r.getCreatedAt() == null ? null : r.getCreatedAt().toString());
            runs.add(rm);
            n++;
        }
        root.put("recentRuns", runs);
        return List.of(new ContextBlock("BENCHMARK_CASE", caseId.toString(), json(root)));
    }

    // -------------------- publication requests (operator-only) --------------------

    private List<ContextBlock> requests(User user) {
        if (!authorizationService.isPlatformOperator(user)) {
            return List.of();
        }
        List<PublicationRequest> requestsList = publicationQueryUseCase.listRequests(null);
        Map<UUID, PublicationJob> latestJobByRequest = new LinkedHashMap<>();
        for (PublicationJob j : publicationQueryUseCase.listJobs(null)) {
            if (j == null || j.getRequestId() == null) {
                continue;
            }
            latestJobByRequest.merge(j.getRequestId(), j, (a, b) ->
                    (a.getCreatedAt() == null || (b.getCreatedAt() != null && b.getCreatedAt().isAfter(a.getCreatedAt()))) ? b : a);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        for (PublicationRequest r : requestsList) {
            if (r == null || n >= LIST_CAP) { n++; continue; }
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("entityType", r.getEntityType() == null ? null : r.getEntityType().name());
            rm.put("entityId", r.getEntityId());
            rm.put("version", r.getVersion());
            rm.put("canonicalName", r.getCanonicalName());
            rm.put("author", r.getAuthor());
            rm.put("status", r.getStatus() == null ? null : r.getStatus().name());
            rm.put("approvalCount", r.getApprovalCount());
            rm.put("requiredApprovals", r.getRequiredApprovals());
            rm.put("updatedAt", r.getUpdatedAt() == null ? null : r.getUpdatedAt().toString());
            rm.put("lastError", redact(capHead(r.getLastError(), LAST_ERROR_CAP)));
            PublicationJob j = latestJobByRequest.get(r.getId());
            if (j != null) {
                Map<String, Object> jm = new LinkedHashMap<>();
                jm.put("status", j.getStatus() == null ? null : j.getStatus().name());
                jm.put("step", j.getStep());
                jm.put("attemptNo", j.getAttemptNo());
                jm.put("commitSha", j.getCommitSha());
                jm.put("branchName", j.getBranchName());
                jm.put("prUrl", j.getPrUrl());
                jm.put("error", redact(capHead(j.getError(), LAST_ERROR_CAP)));
                rm.put("latestJob", jm);
            }
            items.add(rm);
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > LIST_CAP);
        root.put("requests", items);
        return List.of(new ContextBlock("PUBLICATION_REQUESTS", "requests", json(root)));
    }

    // -------------------- schedule --------------------

    private List<ContextBlock> scheduleList(User user) {
        List<RunScheduleEntity> schedules = authorizationService.listAccessibleSchedules(user, null);
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        for (RunScheduleEntity s : schedules) {
            if (s == null || n >= SCHEDULE_CAP) { n++; continue; }
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("id", s.getId() == null ? null : s.getId().toString());
            sm.put("projectId", s.getProjectId() == null ? null : s.getProjectId().toString());
            sm.put("flowCanonicalName", s.getFlowCanonicalName());
            sm.put("cronExpr", s.getCronExpr());
            sm.put("timezone", s.getTimezone());
            sm.put("status", s.getStatus() == null ? null : s.getStatus().name());
            sm.put("nextFireAt", s.getNextFireAt() == null ? null : s.getNextFireAt().toString());
            sm.put("lastFireAt", s.getLastFireAt() == null ? null : s.getLastFireAt().toString());
            sm.put("lastRunStatus", s.getLastRunStatus());
            items.add(sm);
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > SCHEDULE_CAP);
        root.put("schedules", items);
        return List.of(new ContextBlock("SCHEDULE_LIST", "schedule", json(root)));
    }

    // -------------------- gates inbox --------------------

    private List<ContextBlock> gatesInbox(User user) {
        List<GateInstanceEntity> gates = runtimeQueryService.findGateInbox(user);
        List<Map<String, Object>> items = new ArrayList<>();
        int n = 0;
        for (GateInstanceEntity g : gates) {
            if (g == null || n >= GATE_INBOX_CAP) { n++; continue; }
            Map<String, Object> gm = new LinkedHashMap<>();
            gm.put("gateId", g.getId() == null ? null : g.getId().toString());
            gm.put("runId", g.getRunId() == null ? null : g.getRunId().toString());
            gm.put("nodeId", g.getNodeId());
            gm.put("gateKind", g.getGateKind() == null ? null : g.getGateKind().name());
            gm.put("status", g.getStatus() == null ? null : g.getStatus().name());
            gm.put("assigneeRole", g.getAssigneeRole());
            gm.put("openedAt", g.getOpenedAt() == null ? null : g.getOpenedAt().toString());
            String instruction = extractGateInstruction(g.getPayloadJson());
            if (instruction != null) {
                gm.put("instruction", redact(capHead(instruction, INSTRUCTION_CAP)));
            }
            items.add(gm);
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > GATE_INBOX_CAP);
        root.put("gates", items);
        return List.of(new ContextBlock("GATES_INBOX", "gates-inbox", json(root)));
    }

    // -------------------- launch composer --------------------

    private List<ContextBlock> launchComposer(User user) {
        Map<String, Object> root = new LinkedHashMap<>();
        try {
            List<Project> projects = authorizationService.listAccessibleProjects(user);
            List<Map<String, Object>> projectItems = new ArrayList<>();
            int pn = 0;
            for (Project p : projects) {
                if (p == null || pn >= LIST_CAP) { pn++; continue; }
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("id", p.getId() == null ? null : p.getId().toString());
                pm.put("name", p.getName());
                pm.put("status", p.getStatus() == null ? null : p.getStatus().name());
                projectItems.add(pm);
                pn++;
            }
            root.put("projects", Map.of("count", projectItems.size(), "truncated", pn > LIST_CAP, "items", projectItems));
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: launch projects failed: {}", ex.toString());
        }
        try {
            String runtimeAgent = settingsQueryUseCase.getRuntimeSettings(new GetRuntimeSettingsQuery()).codingAgent();
            List<FlowVersion> flows = flowQueryUseCase.listLatest();
            List<Map<String, Object>> flowItems = new ArrayList<>();
            int fn = 0;
            for (FlowVersion v : flows) {
                boolean published = v.getStatus() != null && "PUBLISHED".equals(v.getStatus().name());
                boolean activeLifecycle = v.getLifecycleStatus() == null
                        || "ACTIVE".equals(v.getLifecycleStatus().name());
                boolean agentMatches = runtimeAgent == null || v.getCodingAgent() == null
                        || runtimeAgent.equals(v.getCodingAgent());
                if (!(published && activeLifecycle && agentMatches) || fn >= LIST_CAP) {
                    continue;
                }
                Map<String, Object> fm = new LinkedHashMap<>();
                fm.put("flowId", v.getFlowId());
                fm.put("canonicalName", v.getCanonicalName());
                fm.put("title", v.getTitle());
                fm.put("codingAgent", v.getCodingAgent());
                fm.put("lifecycleStatus", v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name());
                flowItems.add(fm);
                fn++;
            }
            root.put("launchableFlows", Map.of("runtimeAgent", runtimeAgent, "count", flowItems.size(), "items", flowItems));
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: launch flows failed: {}", ex.toString());
        }
        if (root.isEmpty()) {
            return List.of();
        }
        return List.of(new ContextBlock("LAUNCH_COMPOSER", "launch", json(root)));
    }

    // -------------------- autonomy --------------------

    private List<ContextBlock> autonomy(ChatContext context, User user) {
        UUID projectId = parseUuid(firstEntityId(context, "PROJECT"));
        if (projectId == null) {
            return List.of();
        }
        authorizationService.requireProjectView(projectId, user);
        String periodKey = normalizePeriod(context.ui() == null ? null : context.ui().tab());
        ProjectAutonomyResult result = projectAutonomyQueryUseCase.getAutonomy(new GetProjectAutonomyQuery(projectId, periodKey));
        Map<String, Object> root = new LinkedHashMap<>();
        ProjectAutonomyResult.Period period = result.period();
        if (period != null) {
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("key", period.key());
            pm.put("label", period.label());
            root.put("period", pm);
        }
        ProjectAutonomyResult.Summary s = result.summary();
        if (s != null) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("successfulRunsCurrent", s.successfulRunsCurrent());
            sm.put("deltaSuccessfulRuns", s.deltaSuccessfulRuns());
            sm.put("autonomyIndexPct", s.weightedStructuralAutonomyIndexPct());
            sm.put("deltaAutonomyIndexPp", s.deltaWeightedStructuralAutonomyIndexPp());
            sm.put("reworkRequestedCount", s.reworkRequestedCount());
            sm.put("deltaReworkRequestedCount", s.deltaReworkRequestedCount());
            sm.put("inputGateWaitMinutesTotal", s.inputGateWaitMinutesTotal());
            sm.put("approvalGateWaitMinutesTotal", s.approvalGateWaitMinutesTotal());
            root.put("summary", sm);
        }
        if (result.flows() != null) {
            List<Map<String, Object>> flows = new ArrayList<>();
            int n = 0;
            for (ProjectAutonomyResult.FlowRow f : result.flows()) {
                if (f == null || n >= AUTONOMY_FLOWS_CAP) { n++; continue; }
                Map<String, Object> fm = new LinkedHashMap<>();
                fm.put("flowCanonicalName", f.flowCanonicalName());
                fm.put("rowStatus", f.rowStatus());
                fm.put("successfulRunsCurrent", f.successfulRunsCurrent());
                fm.put("deltaSuccessfulRuns", f.deltaSuccessfulRuns());
                if (f.structural() != null) {
                    fm.put("autonomyIndexPctAvg", f.structural().autonomyIndexPctAvg());
                }
                flows.add(fm);
                n++;
            }
            root.put("flows", flows);
        }
        return List.of(new ContextBlock("AUTONOMY", projectId.toString(), json(root)));
    }

    // -------------------- project settings --------------------

    private List<ContextBlock> projectSettings(ChatContext context, User user) {
        UUID projectId = parseUuid(firstEntityId(context, "PROJECT"));
        if (projectId == null) {
            return List.of();
        }
        authorizationService.requireProjectView(projectId, user);
        ProjectResult project = projectQueryUseCase.get(new GetProjectQuery(projectId));
        Map<String, Object> root = new LinkedHashMap<>();
        List<Map<String, Object>> repos = new ArrayList<>();
        for (ProjectRepositoryResult r : project.repositories()) {
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("alias", r.alias());
            rm.put("repoUrl", capHead(r.repoUrl(), REPO_URL_CAP));
            rm.put("defaultBranch", r.defaultBranch());
            repos.add(rm);
        }
        root.put("repositories", repos);
        ProjectPublicationTemplatesResult templates = projectPublicationTemplateService.getTemplates(projectId);
        Map<String, Object> tm = new LinkedHashMap<>();
        tm.put("publishCommitMessageTemplate", redact(capHead(templates.publishCommitMessageTemplate(), TEMPLATE_CAP)));
        tm.put("humanApprovalCommitMessageTemplate", redact(capHead(templates.humanApprovalCommitMessageTemplate(), TEMPLATE_CAP)));
        tm.put("publishPrTitleTemplate", redact(capHead(templates.publishPrTitleTemplate(), TEMPLATE_CAP)));
        tm.put("publishPrBodyTemplate", redact(capHead(templates.publishPrBodyTemplate(), TEMPLATE_CAP)));
        root.put("templates", tm);
        root.put("rulesBootstrapMarkdown", redact(capHead(project.rulesBootstrapMarkdown(), RULES_BOOTSTRAP_CAP)));
        try {
            List<String> aliases = project.repositories().stream().map(ProjectRepositoryResult::alias).toList();
            root.put("generatedRepositoryRulesMarkdown", redact(capHead(repositoryRulesBootstrapSection.render(aliases), GENERATED_RULES_CAP)));
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: generated rules render failed: {}", ex.toString());
        }
        return List.of(new ContextBlock("PROJECT_SETTINGS", projectId.toString(), json(root)));
    }

    // -------------------- settings (admin-viewable, secrets excluded) --------------------

    private List<ContextBlock> settings(User user) {
        authorizationService.requireSettingsView(user);
        SettingsService.RuntimeSettings s = settingsQueryUseCase.getRuntimeSettings(new GetRuntimeSettingsQuery());
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("workspaceRoot", redact(s.workspaceRoot()));
        root.put("codingAgent", s.codingAgent());
        root.put("promptLanguage", s.promptLanguage());
        root.put("aiTimeoutSeconds", s.aiTimeoutSeconds());
        root.put("acpIdleTimeoutSeconds", s.acpIdleTimeoutSeconds());
        root.put("acpMaxLiveProcesses", s.acpMaxLiveProcesses());
        root.put("allowParallelRuns", s.allowParallelRuns());
        root.put("agentLoginShellEnabled", s.agentLoginShellEnabled());
        root.put("agentSettingsJsonEnabled", s.agentSettingsJsonEnabled());
        if (authorizationService.isPlatformOperator(user)) {
            try {
                AcpRuntimeStatusSnapshot snap = executionQueryUseCase.getAcpProcessesStatus();
                Map<String, Object> acp = new LinkedHashMap<>();
                acp.put("liveProcesses", snap.liveProcesses());
                acp.put("maxLiveProcesses", snap.maxLiveProcesses());
                root.put("acpStatus", acp);
            } catch (RuntimeException ex) {
                log.debug("assistant page-context: acp status failed: {}", ex.toString());
            }
        }
        return List.of(new ContextBlock("SETTINGS_RUNTIME", "settings", json(root)));
    }

    // -------------------- users (admin-only, empty-block fallback for non-admins) --------------------

    private List<ContextBlock> users(User user) {
        try {
            authorizationService.requireUsersManage(user);
        } catch (ForbiddenException ex) {
            return List.of();
        }
        Map<String, Object> root = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> teams = new ArrayList<>();
            int tn = 0;
            for (Team t : teamService.list()) {
                if (t == null || tn >= USERS_TEAMS_CAP) { tn++; continue; }
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("id", t.getId() == null ? null : t.getId().toString());
                tm.put("name", t.getName());
                tm.put("defaultTeam", t.isDefaultTeam());
                tm.put("status", t.getStatus() == null ? null : t.getStatus().name());
                teams.add(tm);
                tn++;
            }
            root.put("teams", teams);
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: teams failed: {}", ex.toString());
        }
        try {
            List<Map<String, Object>> users = new ArrayList<>();
            int un = 0;
            for (UserResult ur : userManagementQueryUseCase.listAll()) {
                if (ur == null || un >= USERS_USERS_CAP) { un++; continue; }
                User u = ur.user();
                if (u == null) { continue; }
                Map<String, Object> um = new LinkedHashMap<>();
                um.put("id", u.getId() == null ? null : u.getId().toString());
                um.put("username", u.getUsername());
                um.put("displayName", u.getDisplayName());
                um.put("globalRole", u.getGlobalRole() == null ? null : u.getGlobalRole().name());
                um.put("teamRole", u.getTeamRole() == null ? null : u.getTeamRole().name());
                um.put("teamId", u.getTeamId() == null ? null : u.getTeamId().toString());
                um.put("enabled", u.isEnabled());
                um.put("createdAt", u.getCreatedAt() == null ? null : u.getCreatedAt().toString());
                users.add(um);
                un++;
            }
            root.put("users", users);
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: users failed: {}", ex.toString());
        }
        if (root.isEmpty()) {
            return List.of();
        }
        return List.of(new ContextBlock("USERS", "users", json(root)));
    }

    // -------------------- helpers --------------------

    private String firstEntityId(ChatContext context, String type) {
        if (context == null || context.entityIds() == null) {
            return null;
        }
        return context.entityIds().stream()
                .filter(e -> e != null && type.equalsIgnoreCase(e.type()) && e.id() != null && !e.id().isBlank())
                .map(e -> e.id().trim())
                .findFirst().orElse(null);
    }

    private List<String> capTags(List<String> tags) {
        if (tags == null) {
            return List.of();
        }
        return tags.stream().filter(Objects::nonNull).limit(TAGS_CAP).toList();
    }

    private static String codingAgent(Object enumValue) {
        return enumValue == null ? null : enumValue.toString();
    }

    private String extractGateInstruction(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(payloadJson);
            JsonNode instr = node.get("user_instructions");
            if (instr != null && instr.isTextual()) {
                return instr.asText();
            }
        } catch (JsonProcessingException ex) {
            return null;
        }
        return null;
    }

    private static String normalizePeriod(String raw) {
        if ("7d".equals(raw) || "30d".equals(raw) || "90d".equals(raw)) {
            return raw;
        }
        return "30d";
    }

    private String json(Map<String, Object> m) {
        try {
            return objectMapper.writeValueAsString(m);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    private static String redact(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return SecretRedactor.redact(raw);
    }

    private static String capHead(String s, int maxChars) {
        if (s == null || s.length() <= maxChars) {
            return s;
        }
        return s.substring(0, maxChars) + "…[truncated]";
    }

    private static String tailOf(String content, int maxBytes) {
        if (content == null || content.isEmpty()) {
            return "";
        }
        return content.length() <= maxBytes ? content : content.substring(content.length() - maxBytes);
    }

    private static UUID parseUuid(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
