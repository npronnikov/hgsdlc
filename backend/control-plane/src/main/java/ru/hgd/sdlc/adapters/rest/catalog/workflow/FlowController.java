package ru.hgd.sdlc.adapters.rest.catalog.workflow;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.adapters.rest.catalog.CatalogSaveFacade;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowCommandUseCase;
import ru.hgd.sdlc.domain.auth.User;

@RestController
@RequestMapping("/api/flows")
public class FlowController {
    private final FlowCommandUseCase flowCommandUseCase;
    private final FlowYamlParser flowYamlParser;
    private final WorkflowRestMapper mapper;
    private final CatalogSaveFacade saves;

    public FlowController(
            FlowCommandUseCase flowCommandUseCase,
            FlowYamlParser flowYamlParser,
            WorkflowRestMapper mapper,
            CatalogSaveFacade saves
    ) {
        this.flowCommandUseCase = flowCommandUseCase;
        this.flowYamlParser = flowYamlParser;
        this.mapper = mapper;
        this.saves = saves;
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
        return saves.saveFlow(flowId, request, user);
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
}
