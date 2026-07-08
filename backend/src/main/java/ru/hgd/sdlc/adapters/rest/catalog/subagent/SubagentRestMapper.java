package ru.hgd.sdlc.adapters.rest.catalog.subagent;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.subagent.command.*;
import ru.hgd.sdlc.application.catalog.subagent.query.ListPendingPublicationQuery;
import ru.hgd.sdlc.application.catalog.subagent.query.SubagentCatalogQuery;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentCatalogPageResult;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentResult;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentSummaryResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

@Component
public class SubagentRestMapper {
    public SubagentCatalogQuery toCatalogQuery(
            String cursor,
            Integer limit,
            String search,
            String codingAgent,
            String status,
            String teamCode,
            String scope,
            String platformCode,
            String lifecycleStatus,
            String version,
            String tag,
            Boolean hasDescription
    ) {
        return new SubagentCatalogQuery(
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
        );
    }

    public SubagentCatalogQueryResponse toCatalogQueryResponse(SubagentCatalogPageResult page) {
        return new SubagentCatalogQueryResponse(
                page.items().stream().map(this::toSubagentSummaryResponse).toList(),
                page.nextCursor(),
                page.hasMore()
        );
    }

    public List<SubagentSummaryResponse> toSubagentSummaryResponseList(List<SubagentSummaryResult> results) {
        return results.stream().map(this::toSubagentSummaryResponse).toList();
    }

    public SubagentSummaryResponse toSubagentSummaryResponse(SubagentSummaryResult result) {
        return SubagentSummaryResponse.from(result.value());
    }

    public SubagentResponse toSubagentResponse(SubagentResult result) {
        return SubagentResponse.from(result.value());
    }

    public SaveSubagentCommand toSaveCommand(String subagentId, SubagentSaveRequest request, User user) {
        return new SaveSubagentCommand(
                subagentId,
                request.name(),
                request.description(),
                request.subagentId(),
                request.codingAgent(),
                request.teamCode(),
                request.platformCode(),
                request.tags(),
                request.scope(),
                request.lifecycleStatus(),
                request.forkedFrom(),
                request.forkedBy(),
                request.sourceRef(),
                request.sourcePath(),
                request.definitionContent(),
                request.publish(),
                request.release(),
                request.baseVersion(),
                request.resourceVersion(),
                user
        );
    }

    public ApproveSubagentPublicationCommand toApprovePublicationCommand(String subagentId, String version, User user) {
        return new ApproveSubagentPublicationCommand(subagentId, version, user);
    }

    public RejectSubagentPublicationCommand toRejectPublicationCommand(String subagentId, String version, User user) {
        return new RejectSubagentPublicationCommand(subagentId, version, user);
    }

    public DeleteSubagentDraftCommand toDeleteDraftCommand(String subagentId, String version, User user) {
        return new DeleteSubagentDraftCommand(subagentId, version, user);
    }

    public RequestSubagentDeprecationCommand toDeprecationCommand(String subagentId, User user) {
        return new RequestSubagentDeprecationCommand(subagentId, user);
    }

    public ListPendingPublicationQuery toPendingPublicationQuery(User user) {
        return new ListPendingPublicationQuery(user);
    }
}
