package ru.hgd.sdlc.adapters.rest.catalog.skill;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.skill.command.*;
import ru.hgd.sdlc.application.catalog.skill.query.ListPendingPublicationQuery;
import ru.hgd.sdlc.application.catalog.skill.query.SkillCatalogQuery;
import ru.hgd.sdlc.application.catalog.skill.result.*;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

@Component
public class SkillRestMapper {
    public SkillCatalogQuery toCatalogQuery(
            String cursor,
            Integer limit,
            String search,
            String codingAgent,
            String status,
            String teamCode,
            String scope,
            String platformCode,
            String skillKind,
            String lifecycleStatus,
            String version,
            String tag,
            Boolean hasDescription
    ) {
        return new SkillCatalogQuery(
                cursor,
                limit,
                search,
                codingAgent,
                status,
                teamCode,
                scope,
                platformCode,
                skillKind,
                lifecycleStatus,
                version,
                tag,
                hasDescription
        );
    }

    public SkillCatalogQueryResponse toCatalogQueryResponse(SkillCatalogPageResult page) {
        return new SkillCatalogQueryResponse(
                page.items().stream().map(this::toSkillSummaryResponse).toList(),
                page.nextCursor(),
                page.hasMore()
        );
    }

    public List<SkillSummaryResponse> toSkillSummaryResponseList(List<SkillSummaryResult> results) {
        return results.stream().map(this::toSkillSummaryResponse).toList();
    }

    public SkillSummaryResponse toSkillSummaryResponse(SkillSummaryResult result) {
        return SkillSummaryResponse.from(result.value());
    }

    public SkillResponse toSkillResponse(SkillResult result) {
        return SkillResponse.from(result.value());
    }

    public List<SkillFileMetadataResponse> toSkillFileMetadataResponses(List<SkillFileResult> files) {
        return files.stream().map(file -> SkillFileMetadataResponse.from(file.value())).toList();
    }

    public SkillFileContentResponse toSkillFileContentResponse(SkillFileContentResult contentResult) {
        return new SkillFileContentResponse(contentResult.path(), contentResult.textContent());
    }

    public SaveSkillCommand toSaveCommand(String skillId, SkillSaveRequest request, User user) {
        List<SkillFilePayload> files = request.files() == null
                ? List.of()
                : request.files().stream()
                .map(file -> file == null ? null : new SkillFilePayload(file.path(), file.textContent(), file.executable()))
                .toList();
        return new SaveSkillCommand(
                skillId,
                request.name(),
                request.description(),
                request.skillId(),
                request.codingAgent(),
                request.teamCode(),
                request.platformCode(),
                request.tags(),
                request.skillKind(),
                request.scope(),
                request.lifecycleStatus(),
                request.forkedFrom(),
                request.forkedBy(),
                request.sourceRef(),
                request.sourcePath(),
                files,
                request.publish(),
                request.release(),
                request.baseVersion(),
                request.resourceVersion(),
                user
        );
    }

    public ApproveSkillPublicationCommand toApprovePublicationCommand(String skillId, String version, User user) {
        return new ApproveSkillPublicationCommand(skillId, version, user);
    }

    public RejectSkillPublicationCommand toRejectPublicationCommand(String skillId, String version, User user) {
        return new RejectSkillPublicationCommand(skillId, version, user);
    }

    public DeleteSkillDraftCommand toDeleteDraftCommand(String skillId, String version, User user) {
        return new DeleteSkillDraftCommand(skillId, version, user);
    }

    public RequestSkillDeprecationCommand toDeprecationCommand(String skillId, User user) {
        return new RequestSkillDeprecationCommand(skillId, user);
    }

    public ListPendingPublicationQuery toPendingPublicationQuery(User user) {
        return new ListPendingPublicationQuery(user);
    }
}
