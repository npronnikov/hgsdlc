package ru.hgd.sdlc.adapters.rest.catalog.rule;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.catalog.rule.port.in.RuleCommandUseCase;
import ru.hgd.sdlc.application.catalog.rule.port.in.RuleQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

@RestController
@RequestMapping("/api/_legacy/rules")
public class RuleController {
    private final RuleQueryUseCase ruleQueryUseCase;
    private final RuleCommandUseCase ruleCommandUseCase;
    private final RuleRestMapper mapper;

    public RuleController(
            RuleQueryUseCase ruleQueryUseCase,
            RuleCommandUseCase ruleCommandUseCase,
            RuleRestMapper mapper
    ) {
        this.ruleQueryUseCase = ruleQueryUseCase;
        this.ruleCommandUseCase = ruleCommandUseCase;
        this.mapper = mapper;
    }

    @GetMapping
    public List<RuleSummaryResponse> list() {
        return mapper.toRuleSummaryResponseList(ruleQueryUseCase.listLatest());
    }

    @GetMapping("/query")
    public RuleCatalogQueryResponse query(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String codingAgent,
            @RequestParam(required = false) String teamCode,
            @RequestParam(required = false) String platformCode,
            @RequestParam(required = false) String ruleKind,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String lifecycleStatus,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) Boolean hasDescription
    ) {
        return mapper.toCatalogQueryResponse(
                ruleQueryUseCase.queryLatestForCatalog(
                        mapper.toCatalogQuery(
                                cursor,
                                limit,
                                search,
                                codingAgent,
                                teamCode,
                                platformCode,
                                ruleKind,
                                scope,
                                lifecycleStatus,
                                tag,
                                status,
                                version,
                                hasDescription
                        )
                )
        );
    }

    @GetMapping("/{ruleId}")
    public RuleResponse get(@PathVariable String ruleId) {
        return mapper.toRuleResponse(ruleQueryUseCase.getLatest(ruleId));
    }

    @GetMapping("/{ruleId}/versions")
    public List<RuleSummaryResponse> versions(@PathVariable String ruleId) {
        return mapper.toRuleSummaryResponseList(ruleQueryUseCase.getVersions(ruleId));
    }

    @GetMapping("/{ruleId}/versions/{version}")
    public RuleResponse getVersion(@PathVariable String ruleId, @PathVariable String version) {
        return mapper.toRuleResponse(ruleQueryUseCase.getVersion(ruleId, version));
    }

    @DeleteMapping("/{ruleId}/versions/{version}/draft")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    public ResponseEntity<Void> deleteDraft(
            @PathVariable String ruleId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        ruleCommandUseCase.deleteDraft(mapper.toDeleteDraftCommand(ruleId, version, user));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{ruleId}/save")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    @Idempotent(scope = "rules.save")
    public RuleResponse save(
            @PathVariable String ruleId,
            @RequestBody RuleSaveRequest request,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toRuleResponse(
                ruleCommandUseCase.save(mapper.toSaveCommand(ruleId, request, user))
        );
    }

    @PostMapping("/{ruleId}/deprecate")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    public RuleResponse deprecate(
            @PathVariable String ruleId,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toRuleResponse(ruleCommandUseCase.requestDeprecation(mapper.toDeprecationCommand(ruleId, user)));
    }
}
