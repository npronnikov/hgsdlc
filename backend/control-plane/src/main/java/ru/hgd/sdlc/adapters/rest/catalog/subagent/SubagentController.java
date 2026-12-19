package ru.hgd.sdlc.adapters.rest.catalog.subagent;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.adapters.rest.catalog.CatalogSaveFacade;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentCommandUseCase;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

@RestController
@RequestMapping("/api/subagents")
public class SubagentController {
    private final SubagentQueryUseCase subagentQueryUseCase;
    private final SubagentCommandUseCase subagentCommandUseCase;
    private final SubagentRestMapper mapper;
    private final CatalogSaveFacade saves;

    public SubagentController(
            SubagentQueryUseCase subagentQueryUseCase,
            SubagentCommandUseCase subagentCommandUseCase,
            SubagentRestMapper mapper,
            CatalogSaveFacade saves
    ) {
        this.subagentQueryUseCase = subagentQueryUseCase;
        this.subagentCommandUseCase = subagentCommandUseCase;
        this.mapper = mapper;
        this.saves = saves;
    }

    @GetMapping
    public List<SubagentSummaryResponse> list(
            @RequestParam(name = "include_drafts", required = false, defaultValue = "false") boolean includeDrafts,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toSubagentSummaryResponseList(subagentQueryUseCase.listLatest(includeDrafts, user));
    }

    @GetMapping("/query")
    public SubagentCatalogQueryResponse query(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String codingAgent,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String teamCode,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String platformCode,
            @RequestParam(required = false) String lifecycleStatus,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false) Boolean hasDescription
    ) {
        return mapper.toCatalogQueryResponse(
                subagentQueryUseCase.queryLatestForCatalog(
                        mapper.toCatalogQuery(
                                cursor,
                                limit,
                                search,
                                codingAgent,
                                status,
                                teamCode,
                                scope,
                                platformCode,
                                lifecycleStatus,
                                version,
                                tag,
                                hasDescription
                        )
                )
        );
    }

    @GetMapping("/tags")
    public List<String> tags() {
        return subagentQueryUseCase.listTags();
    }

    @GetMapping("/pending-publication")
    public List<SubagentSummaryResponse> pendingPublication(@AuthenticationPrincipal User user) {
        return mapper.toSubagentSummaryResponseList(
                subagentQueryUseCase.listPendingPublication(mapper.toPendingPublicationQuery(user))
        );
    }

    @PostMapping("/{subagentId}/versions/{version}/approve")
    public SubagentResponse approve(
            @PathVariable String subagentId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toSubagentResponse(
                subagentCommandUseCase.approvePublication(mapper.toApprovePublicationCommand(subagentId, version, user))
        );
    }

    @PostMapping("/{subagentId}/versions/{version}/reject")
    public SubagentResponse reject(
            @PathVariable String subagentId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toSubagentResponse(
                subagentCommandUseCase.rejectPublication(mapper.toRejectPublicationCommand(subagentId, version, user))
        );
    }

    @DeleteMapping("/{subagentId}/versions/{version}/draft")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    public ResponseEntity<Void> deleteDraft(
            @PathVariable String subagentId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        subagentCommandUseCase.deleteDraft(mapper.toDeleteDraftCommand(subagentId, version, user));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{subagentId}")
    public SubagentResponse get(@PathVariable String subagentId) {
        return mapper.toSubagentResponse(subagentQueryUseCase.getLatest(subagentId));
    }

    @GetMapping("/{subagentId}/versions")
    public List<SubagentSummaryResponse> versions(@PathVariable String subagentId) {
        return mapper.toSubagentSummaryResponseList(subagentQueryUseCase.getVersions(subagentId));
    }

    @GetMapping("/{subagentId}/versions/{version}")
    public SubagentResponse getVersion(@PathVariable String subagentId, @PathVariable String version) {
        return mapper.toSubagentResponse(subagentQueryUseCase.getVersion(subagentId, version));
    }

    @PostMapping("/{subagentId}/save")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    @Idempotent(scope = "subagents.save")
    public SubagentResponse save(
            @PathVariable String subagentId,
            @RequestBody SubagentSaveRequest request,
            @AuthenticationPrincipal User user
    ) {
        return saves.saveSubagent(subagentId, request, user);
    }

    @PostMapping("/{subagentId}/deprecate")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    public SubagentResponse deprecate(
            @PathVariable String subagentId,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toSubagentResponse(subagentCommandUseCase.requestDeprecation(mapper.toDeprecationCommand(subagentId, user)));
    }
}
