package ru.hgd.sdlc.adapters.rest.catalog.workflow;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.command.DeleteFlowDraftCommand;
import ru.hgd.sdlc.application.catalog.workflow.command.RequestFlowDeprecationCommand;
import ru.hgd.sdlc.application.catalog.workflow.command.SaveFlowCommand;
import ru.hgd.sdlc.application.catalog.workflow.query.FlowCatalogQuery;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowCatalogPage;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

@Component
public class WorkflowRestMapper {
    public FlowCatalogQuery toCatalogQuery(
            String cursor,
            Integer limit,
            String search,
            String codingAgent,
            String teamCode,
            String scope,
            String platformCode,
            String flowKind,
            String riskLevel,
            String lifecycleStatus,
            String tag,
            String status,
            String version,
            Boolean hasDescription
    ) {
        return new FlowCatalogQuery(
                cursor,
                limit,
                search,
                codingAgent,
                teamCode,
                scope,
                platformCode,
                flowKind,
                riskLevel,
                lifecycleStatus,
                tag,
                status,
                version,
                hasDescription
        );
    }

    public FlowReadController.FlowCatalogQueryResponse toCatalogQueryResponse(
            FlowCatalogPage page,
            FlowYamlParser flowYamlParser
    ) {
        return new FlowReadController.FlowCatalogQueryResponse(
                page.items().stream().map((item) -> toFlowSummaryResponse(item, flowYamlParser)).toList(),
                page.nextCursor(),
                page.hasMore()
        );
    }

    public FlowResponse toFlowResponse(FlowVersion version, FlowModel model) {
        return FlowResponse.from(version, model);
    }

    public FlowSummaryResponse toFlowSummaryResponse(FlowVersion version, FlowYamlParser flowYamlParser) {
        FlowModel model = summaryModel(version, flowYamlParser);
        return FlowSummaryResponse.from(
                version,
                nodeCount(model),
                model != null && model.isMultirepositoryEnabled()
        );
    }

    /**
     * Node count is a best-effort summary field derived by re-parsing the stored flow YAML. A single
     * flow whose YAML fails strict schema validation must not fail the whole catalog listing with a
     * 400/500 — fall back to an unknown ({@code null}) count for that row instead.
     */
    private FlowModel summaryModel(FlowVersion version, FlowYamlParser flowYamlParser) {
        try {
            return flowYamlParser.parse(version.getFlowYaml());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private Integer nodeCount(FlowModel model) {
        if (model == null) {
            return null;
        }
        return model.getNodes() == null ? 0 : model.getNodes().size();
    }

    public SaveFlowCommand toSaveFlowCommand(String flowId, FlowSaveRequest request, User user) {
        return new SaveFlowCommand(
                flowId,
                request.flowId(),
                request.codingAgent(),
                request.teamCode(),
                request.platformCode(),
                request.tags(),
                request.flowKind(),
                request.riskLevel(),
                request.scope(),
                request.lifecycleStatus(),
                request.forkedFrom(),
                request.forkedBy(),
                request.sourceRef(),
                request.sourcePath(),
                request.flowYaml(),
                request.publish(),
                request.release(),
                request.baseVersion(),
                request.resourceVersion(),
                user
        );
    }

    public DeleteFlowDraftCommand toDeleteDraftCommand(String flowId, String version, User user) {
        return new DeleteFlowDraftCommand(flowId, version, user);
    }

    public RequestFlowDeprecationCommand toRequestDeprecationCommand(String flowId, User user) {
        return new RequestFlowDeprecationCommand(flowId, user);
    }
}
