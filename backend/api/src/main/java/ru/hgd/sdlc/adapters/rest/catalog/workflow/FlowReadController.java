package ru.hgd.sdlc.adapters.rest.catalog.workflow;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.catalog.workflow.FlowReadService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;

import java.util.List;

@RestController
@RequestMapping("/api/flows")
public class FlowReadController {
    private final FlowReadService flows;
    private final FlowYamlParser flowYamlParser;
    private final WorkflowRestMapper mapper;

    public FlowReadController(
            FlowReadService flows,
            FlowYamlParser flowYamlParser,
            WorkflowRestMapper mapper
    ) {
        this.flows = flows;
        this.flowYamlParser = flowYamlParser;
        this.mapper = mapper;
    }

    @GetMapping
    public List<FlowSummaryResponse> list() {
        return flows.listLatest().stream()
                .map((version) -> mapper.toFlowSummaryResponse(version, flowYamlParser))
                .toList();
    }

    @GetMapping("/query")
    public FlowCatalogQueryResponse query(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String codingAgent,
            @RequestParam(required = false) String teamCode,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String platformCode,
            @RequestParam(required = false) String flowKind,
            @RequestParam(required = false) String riskLevel,
            @RequestParam(required = false) String lifecycleStatus,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) Boolean hasDescription
    ) {
        return mapper.toCatalogQueryResponse(
                flows.queryLatestForCatalog(
                        mapper.toCatalogQuery(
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
                        )
                ),
                flowYamlParser
        );
    }

    @GetMapping("/{flowId}")
    public FlowResponse get(@PathVariable String flowId) {
        var version = flows.getLatest(flowId);
        return mapper.toFlowResponse(version, flowYamlParser.parse(version.getFlowYaml()));
    }

    @GetMapping("/{flowId}/versions")
    public List<FlowSummaryResponse> versions(@PathVariable String flowId) {
        return flows.getVersions(flowId).stream().map(FlowSummaryResponse::from).toList();
    }

    @GetMapping("/{flowId}/versions/{version}")
    public FlowResponse getVersion(@PathVariable String flowId, @PathVariable String version) {
        var flowVersion = flows.getVersion(flowId, version);
        return mapper.toFlowResponse(flowVersion, flowYamlParser.parse(flowVersion.getFlowYaml()));
    }

    public record FlowCatalogQueryResponse(
            @JsonProperty("items") List<FlowSummaryResponse> items,
            @JsonProperty("next_cursor") String nextCursor,
            @JsonProperty("has_more") boolean hasMore
    ) {
    }
}
