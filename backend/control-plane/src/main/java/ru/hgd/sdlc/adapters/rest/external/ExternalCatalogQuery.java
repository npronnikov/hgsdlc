package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.WorkflowRestMapper;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillQueryUseCase;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentQueryUseCase;
import ru.hgd.sdlc.application.catalog.workflow.FlowReadService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.project.ProjectRulesTemplateService;
import ru.hgd.sdlc.domain.catalog.skill.SkillLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public class ExternalCatalogQuery {
    private final ExternalProjectQuery projects;
    private final FlowReadService flows;
    private final FlowYamlParser parser;
    private final WorkflowRestMapper workflow;
    private final SkillQueryUseCase skills;
    private final SubagentQueryUseCase subagents;
    private final ProjectRulesTemplateService rules;
    private final ObjectMapper mapper;

    public ExternalCatalogQuery(ExternalProjectQuery projects, FlowReadService flows, FlowYamlParser parser,
                                WorkflowRestMapper workflow, SkillQueryUseCase skills, SubagentQueryUseCase subagents,
                                ProjectRulesTemplateService rules, ObjectMapper mapper) {
        this.projects = projects;
        this.flows = flows;
        this.parser = parser;
        this.workflow = workflow;
        this.skills = skills;
        this.subagents = subagents;
        this.rules = rules;
        this.mapper = mapper;
    }

    public record Flow(@JsonProperty("flow_canonical_name") String canonicalName, String title, String description,
                       String version, String status, List<String> tags, boolean multirepository) {}

    public record Component(@JsonProperty("canonical_name") String canonicalName, String title, String description,
                            String version, String status, List<String> tags) {}

    public record Rule(String provider, @JsonProperty("target_file") String targetFile, String kind,
                       String description, @JsonInclude(JsonInclude.Include.ALWAYS) String version) {}

    ExternalPage<Rule> rules(ExternalActor actor, String search, int limit, String cursor) {
        String filter = normalize(search);
        var templates = rules.listTemplates().stream()
                .map(template -> new Rule(template.provider(), template.targetFile(), "template",
                        "Project rules template for " + template.provider() + " (" + template.targetFile() + ")", null))
                .filter(row -> normalize(row.description()).contains(filter))
                .toList();
        return ExternalPage.of(mapper, actor, "rules", filter, limit, cursor, templates, Rule::provider);
    }

    void requireCatalogAccess(ExternalActor actor) {
        if (projects.visibleProjects(actor).isEmpty()) {
            throw new ForbiddenException("Catalog access requires a visible project");
        }
    }

    ExternalPage<Flow> flows(ExternalActor actor, String search, int limit, String cursor) {
        String filter = normalize(search);
        var rows = flows.listLatest().stream()
                .filter(row -> row.getStatus() == FlowStatus.PUBLISHED
                        && row.getPublicationStatus() == PublicationStatus.PUBLISHED
                        && (row.getLifecycleStatus() == null || row.getLifecycleStatus() == FlowLifecycleStatus.ACTIVE))
                .filter(row -> matches(filter, row.getCanonicalName(), row.getTitle(), row.getDescription(), row.getTags()))
                .sorted(Comparator.comparing(FlowVersion::getCanonicalName))
                .toList();
        var page = ExternalPage.of(mapper, actor, "flows", filter, limit, cursor, rows, FlowVersion::getCanonicalName);
        var items = page.items().stream().map(row -> {
            var summary = workflow.toFlowSummaryResponse(row, parser);
            return new Flow(row.getCanonicalName(), row.getTitle(), row.getDescription(), row.getVersion(),
                    "published", tags(row.getTags()), Boolean.TRUE.equals(summary.multirepository()));
        }).toList();
        return new ExternalPage<>(items, page.nextCursor());
    }

    ExternalPage<Component> skills(ExternalActor actor, String search, int limit, String cursor) {
        var rows = skills.listLatest(false, actor.requireUser()).stream().map(item -> item.value())
                .filter(row -> row.getStatus() == SkillStatus.PUBLISHED
                        && row.getPublicationStatus() == PublicationStatus.PUBLISHED
                        && (row.getLifecycleStatus() == null || row.getLifecycleStatus() == SkillLifecycleStatus.ACTIVE))
                .map(row -> new Component(row.getCanonicalName(), row.getName(), row.getDescription(),
                        row.getVersion(), "published", tags(row.getTags())));
        return components(actor, "skills", search, limit, cursor, rows);
    }

    ExternalPage<Component> subagents(ExternalActor actor, String search, int limit, String cursor) {
        var rows = subagents.listLatest(false, actor.requireUser()).stream().map(item -> item.value())
                .filter(row -> row.getStatus() == SubagentStatus.PUBLISHED
                        && row.getPublicationStatus() == PublicationStatus.PUBLISHED
                        && (row.getLifecycleStatus() == null || row.getLifecycleStatus() == SubagentLifecycleStatus.ACTIVE))
                .map(row -> new Component(row.getCanonicalName(), row.getName(), row.getDescription(),
                        row.getVersion(), "published", tags(row.getTags())));
        return components(actor, "subagents", search, limit, cursor, rows);
    }

    private ExternalPage<Component> components(ExternalActor actor, String scope, String search, int limit,
                                                String cursor, Stream<Component> rows) {
        String filter = normalize(search);
        var sorted = rows.filter(row -> matches(filter, row.canonicalName(), row.title(), row.description(), row.tags()))
                .sorted(Comparator.comparing(Component::canonicalName)).toList();
        return ExternalPage.of(mapper, actor, scope, filter, limit, cursor, sorted, Component::canonicalName);
    }

    private static boolean matches(String filter, String name, String title, String description, List<String> tags) {
        return filter.isEmpty() || normalize(name).contains(filter) || normalize(title).contains(filter)
                || normalize(description).contains(filter) || tags(tags).stream().anyMatch(tag -> normalize(tag).contains(filter));
    }

    private static List<String> tags(List<String> value) {
        return value == null ? List.of() : value;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }
}
