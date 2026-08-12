package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.benchmark.port.in.BenchmarkQueryUseCase;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.application.execution.service.RuntimeQueryService;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.benchmark.BenchmarkCaseEntity;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Operator-only screens (BENCHMARK/BENCHMARK_LAB/REQUESTS) yield empty for non-operators; GATES_INBOX/SCHEDULE are user-scoped.
@Slf4j
@Component
@RequiredArgsConstructor
public class RunScopePageContextResolver implements PageContextResolver {

    private static final int LIST_CAP = 20;
    private static final int GATE_INBOX_CAP = 15;
    private static final int BENCHMARK_CAP = 15;
    private static final int SCHEDULE_CAP = 20;
    private static final int INSTRUCTION_CAP = 240;
    private static final int LAST_ERROR_CAP = 512;

    private final AuthorizeUseCase authorizationService;
    private final RuntimeQueryService runtimeQueryService;
    private final BenchmarkQueryUseCase benchmarkQueryUseCase;
    private final PublicationQueryUseCase publicationQueryUseCase;
    private final SettingsQueryUseCase settingsQueryUseCase;
    private final FlowQueryUseCase flowQueryUseCase;
    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(AssistantScreen screen) {
        return screen == AssistantScreen.BENCHMARK
                || screen == AssistantScreen.BENCHMARK_LAB
                || screen == AssistantScreen.REQUESTS
                || screen == AssistantScreen.SCHEDULE
                || screen == AssistantScreen.GATES_INBOX
                || screen == AssistantScreen.PRODUCT_PIPELINE
                || screen == AssistantScreen.RUN_LAUNCH;
    }

    @Override
    public List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        return switch (screen) {
            case BENCHMARK -> benchmarkList(user);
            case BENCHMARK_LAB -> benchmarkLab(context, user);
            case REQUESTS -> requests(user);
            case SCHEDULE -> scheduleList(user);
            case GATES_INBOX -> gatesInbox(user);
            case PRODUCT_PIPELINE, RUN_LAUNCH -> launchComposer(user);
            default -> List.of();
        };
    }

    private List<AssistantPageContextService.ContextBlock> benchmarkList(User user) {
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
        return List.of(new AssistantPageContextService.ContextBlock("BENCHMARK_LIST", "benchmark", AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> benchmarkLab(ChatContext context, User user) {
        if (!authorizationService.isPlatformOperator(user)) {
            return List.of();
        }
        String idStr = AssistantContextRender.firstEntityId(context, "BENCHMARK_CASE");
        UUID caseId = AssistantContextRender.parseUuid(idStr);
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
        root.put("instruction", AssistantContextRender.redact(AssistantContextRender.capHead(theCase.getInstruction(), 1000)));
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
        return List.of(new AssistantPageContextService.ContextBlock("BENCHMARK_CASE", caseId.toString(), AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> requests(User user) {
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
            rm.put("lastError", AssistantContextRender.redact(AssistantContextRender.capHead(r.getLastError(), LAST_ERROR_CAP)));
            PublicationJob j = latestJobByRequest.get(r.getId());
            if (j != null) {
                Map<String, Object> jm = new LinkedHashMap<>();
                jm.put("status", j.getStatus() == null ? null : j.getStatus().name());
                jm.put("step", j.getStep());
                jm.put("attemptNo", j.getAttemptNo());
                jm.put("commitSha", j.getCommitSha());
                jm.put("branchName", j.getBranchName());
                jm.put("prUrl", j.getPrUrl());
                jm.put("error", AssistantContextRender.redact(AssistantContextRender.capHead(j.getError(), LAST_ERROR_CAP)));
                rm.put("latestJob", jm);
            }
            items.add(rm);
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > LIST_CAP);
        root.put("requests", items);
        return List.of(new AssistantPageContextService.ContextBlock("PUBLICATION_REQUESTS", "requests", AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> scheduleList(User user) {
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
        return List.of(new AssistantPageContextService.ContextBlock("SCHEDULE_LIST", "schedule", AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> gatesInbox(User user) {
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
            String instruction = AssistantContextRender.extractPayloadString(objectMapper, g.getPayloadJson(), "user_instructions");
            if (instruction != null) {
                gm.put("instruction", AssistantContextRender.redact(AssistantContextRender.capHead(instruction, INSTRUCTION_CAP)));
            }
            items.add(gm);
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > GATE_INBOX_CAP);
        root.put("gates", items);
        return List.of(new AssistantPageContextService.ContextBlock("GATES_INBOX", "gates-inbox", AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> launchComposer(User user) {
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
            List<ru.hgd.sdlc.domain.catalog.workflow.FlowVersion> flows = flowQueryUseCase.listLatest();
            List<Map<String, Object>> flowItems = new ArrayList<>();
            int fn = 0;
            for (ru.hgd.sdlc.domain.catalog.workflow.FlowVersion v : flows) {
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
        return List.of(new AssistantPageContextService.ContextBlock("LAUNCH_COMPOSER", "launch", AssistantContextRender.json(objectMapper, root)));
    }
}
