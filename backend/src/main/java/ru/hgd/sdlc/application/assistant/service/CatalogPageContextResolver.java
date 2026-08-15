package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatChange;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillQueryUseCase;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentQueryUseCase;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class CatalogPageContextResolver implements PageContextResolver {

    private static final int LIST_CAP = 20;
    private static final int DESC_CAP = 200;
    private static final int TAGS_CAP = 5;
    private static final int CONTENT_CAP = 16 * 1024;

    private final FlowQueryUseCase flowQueryUseCase;
    private final SkillQueryUseCase skillQueryUseCase;
    private final SubagentQueryUseCase subagentQueryUseCase;
    private final AuthorizeUseCase authorizationService;
    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(AssistantScreen screen) {
        return screen == AssistantScreen.FLOWS
                || screen == AssistantScreen.SKILLS
                || screen == AssistantScreen.SUBAGENTS
                || screen == AssistantScreen.FLOW_EDITOR
                || screen == AssistantScreen.SKILL_EDITOR
                || screen == AssistantScreen.SUBAGENT_EDITOR;
    }

    @Override
    public List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        return switch (screen) {
            case FLOWS -> flowsList();
            case SKILLS -> skillsList();
            case SUBAGENTS -> subagentsList();
            case FLOW_EDITOR -> flowEditor(context, user);
            case SKILL_EDITOR -> skillEditor(context, user);
            case SUBAGENT_EDITOR -> subagentEditor(context, user);
            default -> List.of();
        };
    }

    private List<AssistantPageContextService.ContextBlock> flowsList() {
        List<FlowVersion> flows = flowQueryUseCase.listLatest();
        Map<String, Object> root = listRoot(flows, LIST_CAP);
        return List.of(new AssistantPageContextService.ContextBlock("FLOWS_LIST", "flows", AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> skillsList() {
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
        return List.of(new AssistantPageContextService.ContextBlock("SKILLS_LIST", "skills", AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> subagentsList() {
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
        return List.of(new AssistantPageContextService.ContextBlock("SUBAGENTS_LIST", "subagents", AssistantContextRender.json(objectMapper, root)));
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
            fm.put("description", AssistantContextRender.redactCapped(v.getDescription(), DESC_CAP));
            fm.put("status", v.getStatus() == null ? null : v.getStatus().name());
            fm.put("lifecycleStatus", v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name());
            fm.put("codingAgent", v.getCodingAgent());
            fm.put("scope", v.getScope());
            fm.put("flowKind", v.getFlowKind());
            fm.put("riskLevel", v.getRiskLevel());
            fm.put("teamCode", v.getTeamCode());
            fm.put("tags", AssistantContextRender.capTags(v.getTags(), TAGS_CAP));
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
        m.put("description", AssistantContextRender.redactCapped(description, DESC_CAP));
        m.put("codingAgent", codingAgent);
        m.put("scope", scope);
        if (kind != null) {
            m.put("kind", kind);
        }
        m.put("status", status);
        m.put("lifecycleStatus", lifecycleStatus);
        m.put("tags", AssistantContextRender.capTags(tags, TAGS_CAP));
        return m;
    }

    private List<AssistantPageContextService.ContextBlock> flowEditor(ChatContext context, User user) {
        String flowId = AssistantContextRender.firstEntityId(context, "FLOW");
        // Create screen (/flows/create) ships no FLOW entity id — there is nothing saved
        // yet, but the live draft + problems must still reach the assistant.
        ChatChange live = liveFlowEditorChange(context);
        if (flowId == null && live == null) {
            return List.of();
        }
        authorizationService.requireCatalogView(user);
        List<AssistantPageContextService.ContextBlock> blocks = new ArrayList<>();

        if (flowId != null) {
            FlowVersion v = flowQueryUseCase.getLatest(flowId);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("flowId", v.getFlowId());
            m.put("canonicalName", v.getCanonicalName());
            m.put("version", v.getVersion());
            m.put("title", v.getTitle());
            m.put("description", AssistantContextRender.redactCapped(v.getDescription(), 1000));
            m.put("status", v.getStatus() == null ? null : v.getStatus().name());
            m.put("lifecycleStatus", v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name());
            m.put("publicationStatus", v.getPublicationStatus() == null ? null : v.getPublicationStatus().name());
            m.put("codingAgent", v.getCodingAgent());
            m.put("scope", v.getScope());
            m.put("flowKind", v.getFlowKind());
            m.put("riskLevel", v.getRiskLevel());
            m.put("startNodeId", v.getStartNodeId());
            m.put("tags", AssistantContextRender.capTags(v.getTags(), TAGS_CAP));
            // YAML is structured: keep the HEAD (a truncated tail is invalid YAML). The
            // capHead marker "…[truncated]" signals the cut. tailOf is reserved for NODE_LOG.
            m.put("flowYaml", AssistantContextRender.redactCapped(v.getFlowYaml(), CONTENT_CAP));
            blocks.add(new AssistantPageContextService.ContextBlock("FLOW", flowId, AssistantContextRender.json(objectMapper, m)));
        }

        // Unsaved live editor state — only present when the Flow Editor ships its current
        // (dirty) snapshot. Emitted as a SEPARATE block so the assistant sees both the
        // saved baseline (above) and the in-flight edits on top; distinct source => the
        // page_data dedup never collapses the two. Reuses the same head-cap + redaction
        // path as the saved YAML so secrets are scrubbed and size stays bounded.
        if (live != null) {
            // 'new' matches the proposals-skill contract for not-yet-saved flows.
            String unsavedId = flowId != null ? flowId : "new";
            Map<String, Object> u = new LinkedHashMap<>();
            u.put("flowId", unsavedId);
            u.put("selectedNodeId", live.selectedNodeId());
            u.put("validationErrors", live.validationErrors());
            u.put("currentYaml", AssistantContextRender.redactCapped(live.currentYaml(), CONTENT_CAP));
            blocks.add(new AssistantPageContextService.ContextBlock(
                    "FLOW_UNSAVED", unsavedId, AssistantContextRender.json(objectMapper, u)));
        }
        return blocks;
    }

    private static ChatChange liveFlowEditorChange(ChatContext context) {
        List<ChatChange> changes = context.changes();
        if (changes == null || changes.isEmpty()) {
            return null;
        }
        return changes.stream()
                .filter(c -> c != null && c.currentYaml() != null && !c.currentYaml().isBlank())
                .findFirst()
                .orElse(null);
    }

    private List<AssistantPageContextService.ContextBlock> skillEditor(ChatContext context, User user) {
        String skillId = AssistantContextRender.firstEntityId(context, "SKILL");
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
        m.put("description", AssistantContextRender.redactCapped(v.getDescription(), 1000));
        m.put("codingAgent", codingAgent(v.getCodingAgent()));
        m.put("scope", v.getScope());
        m.put("skillKind", v.getSkillKind());
        m.put("status", v.getStatus() == null ? null : v.getStatus().name());
        m.put("lifecycleStatus", v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name());
        m.put("tags", AssistantContextRender.capTags(v.getTags(), TAGS_CAP));
        m.put("skillMarkdown", AssistantContextRender.redactCapped(v.getSkillMarkdown(), CONTENT_CAP));
        return List.of(new AssistantPageContextService.ContextBlock("SKILL", skillId, AssistantContextRender.json(objectMapper, m)));
    }

    private List<AssistantPageContextService.ContextBlock> subagentEditor(ChatContext context, User user) {
        String subagentId = AssistantContextRender.firstEntityId(context, "SUBAGENT");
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
        m.put("description", AssistantContextRender.redactCapped(v.getDescription(), 1000));
        m.put("codingAgent", codingAgent(v.getCodingAgent()));
        m.put("scope", v.getScope());
        m.put("status", v.getStatus() == null ? null : v.getStatus().name());
        m.put("lifecycleStatus", v.getLifecycleStatus() == null ? null : v.getLifecycleStatus().name());
        m.put("tags", AssistantContextRender.capTags(v.getTags(), TAGS_CAP));
        // Subagent definition is structured content (YAML/markdown-like): keep HEAD.
        m.put("definitionContent", AssistantContextRender.redactCapped(v.getDefinitionContent(), CONTENT_CAP));
        return List.of(new AssistantPageContextService.ContextBlock("SUBAGENT", subagentId, AssistantContextRender.json(objectMapper, m)));
    }

    private static String codingAgent(Object enumValue) {
        return enumValue == null ? null : enumValue.toString();
    }
}
