package ru.hgd.sdlc.application.catalog.subagent.port.in;

import ru.hgd.sdlc.application.catalog.subagent.query.ListPendingPublicationQuery;
import ru.hgd.sdlc.application.catalog.subagent.query.SubagentCatalogQuery;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentCatalogPageResult;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentResult;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentSummaryResult;

import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

public interface SubagentQueryUseCase {
    List<SubagentSummaryResult> listLatest();

    List<SubagentSummaryResult> listLatest(boolean includeDrafts, User user);

    SubagentCatalogPageResult queryLatestForCatalog(SubagentCatalogQuery query);

    List<String> listTags();

    List<SubagentSummaryResult> listPendingPublication(ListPendingPublicationQuery query);

    SubagentResult getLatest(String subagentId);

    List<SubagentSummaryResult> getVersions(String subagentId);

    SubagentResult getVersion(String subagentId, String version);
}
