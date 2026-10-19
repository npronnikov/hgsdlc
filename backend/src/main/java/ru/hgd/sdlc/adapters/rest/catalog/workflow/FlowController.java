package ru.hgd.sdlc.adapters.rest.catalog.workflow;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.Valid;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowValidationResult;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowCommandUseCase;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

@RestController
@RequestMapping("/api/flows")
public class FlowController {
    private final FlowQueryUseCase flowQueryUseCase;
    private final FlowCommandUseCase flowCommandUseCase;
    private final FlowYamlParser flowYamlParser;
    private final WorkflowRestMapper mapper;
    private final AuthorizeUseCase authorization;

    public FlowController(
            FlowQueryUseCase flowQueryUseCase,
            FlowCommandUseCase flowCommandUseCase,
            FlowYamlParser flowYamlParser,
            WorkflowRestMapper mapper,
            AuthorizeUseCase authorization
    ) {
        this.flowQueryUseCase = flowQueryUseCase;
        this.flowCommandUseCase = flowCommandUseCase;
        this.flowYamlParser = flowYamlParser;
        this.mapper = mapper;
        this.authorization = authorization;
    }

    @PostMapping("/validate")
    public FlowValidationResult validate(
            @Valid @RequestBody FlowValidationRequest request,
            @AuthenticationPrincipal User user) {
        authorization.requireCatalogView(user);
        return flowQueryUseCase.validate(request.flowYaml());
    }

    public record FlowValidationRequest(
            @JsonProperty("flow_yaml") @NotBlank String flowYaml) {}

    @GetMapping
    public List<FlowSummaryResponse> list() {
        return flowQueryUseCase.listLatest().stream()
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
                flowQueryUseCase.queryLatestForCatalog(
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
        var version = flowQueryUseCase.getLatest(flowId);
        return mapper.toFlowResponse(version, flowYamlParser.parse(version.getFlowYaml()));
    }

    @GetMapping("/{flowId}/versions")
    public List<FlowSummaryResponse> versions(@PathVariable String flowId) {
        return flowQueryUseCase.getVersions(flowId).stream().map(FlowSummaryResponse::from).toList();
    }

    @GetMapping("/{flowId}/versions/{version}")
    public FlowResponse getVersion(@PathVariable String flowId, @PathVariable String version) {
        var flowVersion = flowQueryUseCase.getVersion(flowId, version);
        return mapper.toFlowResponse(flowVersion, flowYamlParser.parse(flowVersion.getFlowYaml()));
    }

    @DeleteMapping("/{flowId}/versions/{version}/draft")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    public ResponseEntity<Void> deleteDraft(
            @PathVariable String flowId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        flowCommandUseCase.deleteDraft(mapper.toDeleteDraftCommand(flowId, version, user));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{flowId}/save")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    @Idempotent(scope = "flows.save")
    public FlowResponse save(
            @PathVariable String flowId,
            @RequestBody FlowSaveRequest request,
            @AuthenticationPrincipal User user
    ) {
        var saved = flowCommandUseCase.save(mapper.toSaveFlowCommand(flowId, request, user));
        return mapper.toFlowResponse(saved, flowYamlParser.parse(saved.getFlowYaml()));
    }

    @PostMapping("/{flowId}/deprecate")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    public FlowResponse deprecate(
            @PathVariable String flowId,
            @AuthenticationPrincipal User user
    ) {
        var saved = flowCommandUseCase.requestDeprecation(mapper.toRequestDeprecationCommand(flowId, user));
        return mapper.toFlowResponse(saved, flowYamlParser.parse(saved.getFlowYaml()));
    }

    public record FlowCatalogQueryResponse(
            @JsonProperty("items") List<FlowSummaryResponse> items,
            @JsonProperty("next_cursor") String nextCursor,
            @JsonProperty("has_more") boolean hasMore
    ) {
    }
}
