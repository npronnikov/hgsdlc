package ru.hgd.sdlc.application.catalog.rule.port.in;

import ru.hgd.sdlc.application.catalog.rule.query.RuleCatalogQuery;
import ru.hgd.sdlc.application.catalog.rule.result.RuleCatalogPageResult;
import ru.hgd.sdlc.application.catalog.rule.result.RuleResult;
import ru.hgd.sdlc.application.catalog.rule.result.RuleSummaryResult;

import java.util.List;

public interface RuleQueryUseCase {
    List<RuleSummaryResult> listLatest();

    RuleCatalogPageResult queryLatestForCatalog(RuleCatalogQuery query);

    RuleResult getLatest(String ruleId);

    List<RuleSummaryResult> getVersions(String ruleId);

    RuleResult getVersion(String ruleId, String version);
}
