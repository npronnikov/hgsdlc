package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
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
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class ProjectPageContextResolver implements PageContextResolver {

    private static final int LIST_CAP = 20;
    private static final int AUTONOMY_FLOWS_CAP = 10;
    private static final int DESC_CAP = 200;
    private static final int REPO_URL_CAP = 80;
    private static final int TEMPLATE_CAP = 2048;
    private static final int RULES_BOOTSTRAP_CAP = 8192;
    private static final int GENERATED_RULES_CAP = 4096;

    private final AuthorizeUseCase authorizationService;
    private final ProjectAutonomyQueryUseCase projectAutonomyQueryUseCase;
    private final ProjectQueryUseCase projectQueryUseCase;
    private final ProjectPublicationTemplateService projectPublicationTemplateService;
    private final RepositoryRulesBootstrapSection repositoryRulesBootstrapSection;
    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(AssistantScreen screen) {
        return screen == AssistantScreen.PROJECTS
                || screen == AssistantScreen.AUTONOMY
                || screen == AssistantScreen.PROJECT_SETTINGS;
    }

    @Override
    public List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        return switch (screen) {
            case PROJECTS -> projectsList(user);
            case AUTONOMY -> autonomy(context, user);
            case PROJECT_SETTINGS -> projectSettings(context, user);
            default -> List.of();
        };
    }

    private List<AssistantPageContextService.ContextBlock> projectsList(User user) {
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
            pm.put("description", AssistantContextRender.redactCapped(p.getDescription(), DESC_CAP));
            pm.put("teamId", p.getTeamId() == null ? null : p.getTeamId().toString());
            pm.put("scmProviderId", p.getScmProviderId() == null ? null : p.getScmProviderId().toString());
            items.add(pm);
            n++;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("count", items.size());
        root.put("truncated", n > LIST_CAP);
        root.put("projects", items);
        return List.of(new AssistantPageContextService.ContextBlock("PROJECTS_LIST", "projects", AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> autonomy(ChatContext context, User user) {
        UUID projectId = AssistantContextRender.parseUuid(AssistantContextRender.firstEntityId(context, "PROJECT"));
        if (projectId == null) {
            return List.of();
        }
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
        return List.of(new AssistantPageContextService.ContextBlock("AUTONOMY", projectId.toString(), AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> projectSettings(ChatContext context, User user) {
        UUID projectId = AssistantContextRender.parseUuid(AssistantContextRender.firstEntityId(context, "PROJECT"));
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
            rm.put("repoUrl", AssistantContextRender.capHead(r.repoUrl(), REPO_URL_CAP));
            rm.put("defaultBranch", r.defaultBranch());
            repos.add(rm);
        }
        root.put("repositories", repos);
        ProjectPublicationTemplatesResult templates = projectPublicationTemplateService.getTemplates(projectId);
        Map<String, Object> tm = new LinkedHashMap<>();
        tm.put("publishCommitMessageTemplate", AssistantContextRender.redactCapped(templates.publishCommitMessageTemplate(), TEMPLATE_CAP));
        tm.put("humanApprovalCommitMessageTemplate", AssistantContextRender.redactCapped(templates.humanApprovalCommitMessageTemplate(), TEMPLATE_CAP));
        tm.put("publishPrTitleTemplate", AssistantContextRender.redactCapped(templates.publishPrTitleTemplate(), TEMPLATE_CAP));
        tm.put("publishPrBodyTemplate", AssistantContextRender.redactCapped(templates.publishPrBodyTemplate(), TEMPLATE_CAP));
        tm.put("takeoverSnapshotCommitMessageTemplate", AssistantContextRender.redactCapped(templates.takeoverSnapshotCommitMessageTemplate(), TEMPLATE_CAP));
        tm.put("failureSnapshotCommitMessageTemplate", AssistantContextRender.redactCapped(templates.failureSnapshotCommitMessageTemplate(), TEMPLATE_CAP));
        root.put("templates", tm);
        root.put("rulesBootstrapMarkdown", AssistantContextRender.redactCapped(project.rulesBootstrapMarkdown(), RULES_BOOTSTRAP_CAP));
        try {
            List<String> aliases = project.repositories().stream().map(ProjectRepositoryResult::alias).toList();
            root.put("generatedRepositoryRulesMarkdown", AssistantContextRender.redactCapped(repositoryRulesBootstrapSection.render(aliases), GENERATED_RULES_CAP));
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: generated rules render failed: {}", ex.toString());
        }
        return List.of(new AssistantPageContextService.ContextBlock("PROJECT_SETTINGS", projectId.toString(), AssistantContextRender.json(objectMapper, root)));
    }

    private static String normalizePeriod(String raw) {
        if ("7d".equals(raw) || "30d".equals(raw) || "90d".equals(raw)) {
            return raw;
        }
        return "30d";
    }
}
