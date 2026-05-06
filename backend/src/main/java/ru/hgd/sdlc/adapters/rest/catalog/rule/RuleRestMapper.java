package ru.hgd.sdlc.adapters.rest.catalog.rule;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.rule.command.DeleteRuleDraftCommand;
import ru.hgd.sdlc.application.catalog.rule.command.RequestRuleDeprecationCommand;
import ru.hgd.sdlc.application.catalog.rule.command.SaveRuleCommand;
import ru.hgd.sdlc.application.catalog.rule.query.RuleCatalogQuery;
import ru.hgd.sdlc.application.catalog.rule.result.RuleCatalogPageResult;
import ru.hgd.sdlc.application.catalog.rule.result.RuleResult;
import ru.hgd.sdlc.application.catalog.rule.result.RuleSummaryResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

@Component
public class RuleRestMapper {
    public RuleCatalogQuery toCatalogQuery(
            String cursor,
            Integer limit,
            String search,
            String codingAgent,
            String teamCode,
            String platformCode,
            String ruleKind,
            String scope,
            String lifecycleStatus,
            String tag,
            String status,
            String version,
            Boolean hasDescription
    ) {
        return new RuleCatalogQuery(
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
        );
    }

    public RuleCatalogQueryResponse toCatalogQueryResponse(RuleCatalogPageResult page) {
        return new RuleCatalogQueryResponse(
                page.items().stream().map(this::toRuleSummaryResponse).toList(),
                page.nextCursor(),
                page.hasMore()
        );
    }

    public List<RuleSummaryResponse> toRuleSummaryResponseList(List<RuleSummaryResult> results) {
        return results.stream().map(this::toRuleSummaryResponse).toList();
    }

    public RuleSummaryResponse toRuleSummaryResponse(RuleSummaryResult result) {
        return RuleSummaryResponse.from(result.value());
    }

    public RuleResponse toRuleResponse(RuleResult result) {
        return RuleResponse.from(result.value());
    }

    public SaveRuleCommand toSaveCommand(String ruleId, RuleSaveRequest request, User user) {
        return new SaveRuleCommand(
                ruleId,
                request.title(),
                request.description(),
                request.ruleId(),
                request.codingAgent(),
                request.teamCode(),
                request.platformCode(),
                request.tags(),
                request.ruleKind(),
                request.scope(),
                request.lifecycleStatus(),
                request.forkedFrom(),
                request.forkedBy(),
                request.sourceRef(),
                request.sourcePath(),
                request.ruleMarkdown(),
                request.publish(),
                request.release(),
                request.baseVersion(),
                request.resourceVersion(),
                user
        );
    }

    public DeleteRuleDraftCommand toDeleteDraftCommand(String ruleId, String version, User user) {
        return new DeleteRuleDraftCommand(ruleId, version, user);
    }

    public RequestRuleDeprecationCommand toDeprecationCommand(String ruleId, User user) {
        return new RequestRuleDeprecationCommand(ruleId, user);
    }
}
